package idp.app.product

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import idp.app.admin.signedIn
import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.TestTenant
import idp.app.login.text
import idp.catalog.TestProduct
import idp.federation.application.FederationService
import idp.federation.application.SignIn
import idp.identity.application.DirectoryChange
import idp.identity.application.DirectoryService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldBeEmpty
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.slf4j.LoggerFactory
import java.net.http.HttpRequest
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class ProductApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s", "--idp.products.cache-ttl=0s")
        val acme = environment.acme
        val globex = environment.globex
        val products = Products(environment, application)
        val federation = application.getBean(FederationService::class.java)
        val identity = application.getBean(IdentityService::class.java)
        val wiki = products.ready("Wiki")

        afterSpec { application.close() }

        fun backend(
            product: TestProduct = wiki,
            tenant: TestTenant = acme,
        ) = ProductBackend(application, product, tenant)

        fun email(name: String) = "$name@${acme.host}"

        fun audit(product: TestProduct) = with(environment) { application.audit() }.filter { it.actor == Actor.Product(product.id) }

        fun userOf(email: String) = acme.acting { identity.findByLogin(email) }.shouldNotBeNull()

        fun users(): Int = environment.sql.queryForObject("SELECT count(*) FROM ${acme.table("users")}", Int::class.java)!!

        fun invitations(user: UUID): Int =
            environment.sql.queryForObject(
                "SELECT count(*) FROM platform.outbox WHERE aggregate_id = ? AND event_type = 'user.invited'",
                Int::class.java,
                user,
            )!!

        fun securityEvents(action: () -> Unit): List<String> {
            val logger = LoggerFactory.getLogger("idp.security") as Logger
            val events = ListAppender<ILoggingEvent>().also { it.start() }
            logger.addAppender(events)
            try {
                action()
            } finally {
                logger.detachAppender(events)
            }
            return events.list.map { it.formattedMessage }
        }

        context("who may call") {
            test("nobody without a token of a product, and the log alone says why") {
                val token = wiki.token(acme.origin())
                val before = users()
                val (admin, _) = environment.signedIn(application, email("token-less-admin"))
                val body = HttpRequest.BodyPublishers.ofString(userBody(email("never")))

                val events =
                    securityEvents {
                        listOf(
                            Browser(application).send("PUT", PRODUCT_USERS, body),
                            Browser(application).send("PUT", PRODUCT_USERS, body, "Authorization", "Basic $token"),
                            Browser(application).send("PUT", PRODUCT_USERS, body, "Authorization", token),
                            admin.send("PUT", PRODUCT_USERS, body),
                            backend().call("PUT", PRODUCT_USERS, userBody(email("never")), wiki.token(globex.origin())),
                            backend().call(
                                "PUT",
                                PRODUCT_USERS,
                                userBody(email("never")),
                                wiki.token(acme.origin(), signedBy = TestProduct()),
                            ),
                            backend().call("DELETE", "$PRODUCT_USERS/someone", token = "garbage"),
                        ).forEach {
                            it.status shouldBe 401
                            it.header("WWW-Authenticate") shouldBe "Bearer"
                            it.body.shouldBeEmpty()
                        }
                    }

                events.map { it.substringAfter("fault=").substringBefore(' ') } shouldContainExactly
                    listOf("no_token", "no_token", "no_token", "no_token", "audience", "signature", "not_a_token")
                events.forEach { it shouldNotContain token }
                users() shouldBe before + 1
            }

            test("a session beside a token adds nothing and needs no CSRF token") {
                val (admin, _) = environment.signedIn(application, email("beside-admin"))

                val reply =
                    admin.send(
                        "PUT",
                        PRODUCT_USERS,
                        HttpRequest.BodyPublishers.ofString(userBody(email("beside"))),
                        "Authorization",
                        "Bearer ${wiki.token(acme.origin())}",
                    )

                reply.status shouldBe 201
                audit(wiki).map { it.action } shouldHaveSize 2
            }

            test("no other spelling of the path gives a session the rights of a product, or a product those of a session") {
                val (admin, _) = environment.signedIn(application, email("spelling-admin"))
                val body = HttpRequest.BodyPublishers.ofString(userBody(email("spelled")))

                listOf("/api/product;a=b/users", "/api/%70roduct/users", "/api/./product/users").forEach {
                    admin.send("PUT", it, body).status shouldNotBe 201
                }
            }

            test("a token opens nothing but the paths of products") {
                listOf("/api/admin/service-providers", "/api/account/factors").forEach {
                    backend().call("GET", it).status shouldBe 401
                }
            }

            test("a product the tenant does not hold is refused, and one it holds has to wait for its Service Provider") {
                val board = products.register("Board")

                backend(board).ensure(email("board")).run {
                    status shouldBe 403
                    json().text("error") shouldBe "product_not_enabled"
                }

                products.give(board)
                backend(board).ensure(email("board")).run {
                    status shouldBe 503
                    header("Retry-After") shouldBe "30"
                }

                products.bring(board, "Board")
                backend(board).ensure(email("board")).status shouldBe 201
                backend(board, globex).ensure(email("board")).status shouldBe 403
            }

            test("a suspended product is refused everywhere") {
                val paused = products.ready("Paused")
                environment.sql.update("UPDATE platform.catalog_products SET suspended_at = now() WHERE id = ?", paused.id)

                listOf(backend(paused).ensure(email("paused")), backend(paused).remove("someone")).forEach {
                    it.status shouldBe 403
                    it.json().text("error") shouldBe "product_not_enabled"
                }
            }

            test("a tenant that is not active answers as to anyone") {
                val id = globex.context.tenantId
                environment.sql.update("UPDATE platform.tenants SET status = 'SUSPENDED' WHERE id = ?", id)
                try {
                    backend(tenant = globex).ensure("ada@${globex.host}").status shouldBe 403
                } finally {
                    environment.sql.update("UPDATE platform.tenants SET status = 'ACTIVE' WHERE id = ?", id)
                }
            }
        }

        context("giving access") {
            test("creates and invites a user, who then signs in under the subject") {
                val calendar = products.ready("Calendar")

                val reply = backend(calendar).ensure(email("grace"), "Grace Hopper")

                reply.status shouldBe 201
                reply.json().text("status") shouldBe "INVITED"
                val user = userOf(email("grace"))
                user.role shouldBe UserRole.USER
                acme.acting { identity.profile(user.id) }?.name shouldBe "Grace Hopper"
                invitations(user.id) shouldBe 1
                val sp = acme.acting { federation.runningProduct(calendar.id) }.shouldNotBeNull()
                acme
                    .acting { federation.signIn(sp, user.id) }
                    .shouldBeInstanceOf<SignIn.Granted>()
                    .subject.nameId shouldBe
                    reply.json().text("subject")
                reply.body shouldNotContain user.id.toString()
                audit(calendar).run {
                    map { it.action }.toSet() shouldBe setOf("user.created", "sp.user_assigned")
                    map { it.target }.toSet() shouldBe setOf(AuditTarget.user(user.id))
                    forEach { it.ip.shouldNotBeNull() }
                }
            }

            test("a repeat answers the same subject with 200 and writes nothing") {
                val first = backend().ensure(email("repeated"))
                val written = audit(wiki).size

                val again = backend().ensure(email("repeated").uppercase(), "Another Name")

                first.status shouldBe 201
                again.status shouldBe 200
                again.json() shouldBe first.json()
                audit(wiki) shouldHaveSize written
                invitations(userOf(email("repeated")).id) shouldBe 1
            }

            test("calls at the same time end in one user, one invitation and one subject") {
                val callers = Executors.newFixedThreadPool(6)

                val replies =
                    try {
                        callers.invokeAll(List(6) { Callable { backend().ensure(email("parallel")) } }).map { it.get() }
                    } finally {
                        callers.shutdownNow()
                    }

                replies.map { it.status }.sorted() shouldBe listOf(200, 200, 200, 200, 200, 201)
                replies.map { it.json().text("subject") }.toSet() shouldHaveSize 1
                invitations(userOf(email("parallel")).id) shouldBe 1
            }

            test("a blocked user and an admin keep what they are") {
                val blocked = with(environment) { application.user(email("blocked"), password = null, status = "BLOCKED") }
                val admin = with(environment) { application.user(email("boss"), password = null, role = UserRole.TENANT_ADMIN) }

                backend().ensure(email("blocked")).run {
                    status shouldBe 200
                    json().text("status") shouldBe "BLOCKED"
                }
                backend().ensure(email("boss")).json().text("status") shouldBe "ACTIVE"

                acme.acting { identity.user(blocked) }?.status?.name shouldBe "BLOCKED"
                acme.acting { identity.user(admin) }?.role shouldBe UserRole.TENANT_ADMIN
            }

            test("works on FREE without CONSOLE_USERS, until the limit of the plan") {
                val taken = environment.invitedOrActive()
                environment.entitle(acme, Plan.FREE, limits = mapOf(Limit.MAX_USERS to taken + 1))
                try {
                    backend().ensure(email("last")).status shouldBe 201
                    backend().ensure(email("one-too-many")).run {
                        status shouldBe 409
                        json().text("error") shouldBe "user_limit_reached"
                    }
                    backend().ensure(email("last")).status shouldBe 200
                } finally {
                    environment.entitle(acme, Plan.HUB)
                }
                acme.acting { identity.findByLogin(email("one-too-many")) } shouldBe null
            }

            test("refuses an address that is none, a name nobody has and a body it does not know") {
                backend().ensure("ada").status shouldBe 422
                backend().ensure(email("ada"), " ").status shouldBe 422
                listOf(
                    "{}",
                    """{"email":null}""",
                    """{"email":"${email("ada")}","username":"ada"}""",
                    """{"username":"${email("ada")}"}""",
                ).forEach {
                    backend().call("PUT", PRODUCT_USERS, it).status shouldBe 422
                }
                listOf("[]", "{", """{"email":"${email("ada")}","role":"TENANT_ADMIN"}""").forEach {
                    backend().call("PUT", PRODUCT_USERS, it).status shouldBe 400
                }
                acme.acting { identity.findByLogin(email("ada")) } shouldBe null
            }
        }

        context("giving access to somebody without an email") {
            test("creates them on FREE without a mail or a link in the answer, and an admin hands over the link") {
                environment.entitle(acme, Plan.FREE, limits = mapOf(Limit.MAX_USERS to environment.invitedOrActive() + 2))
                try {
                    val reply = backend().ensureByUsername("00123")

                    reply.status shouldBe 201
                    reply.json().propertyNames().toSet() shouldBe setOf("subject", "status")
                    reply.json().text("status") shouldBe "INVITED"
                    val user = userOf("00123")
                    invitations(user.id) shouldBe 0
                    val (admin, _) = environment.signedIn(application, email("floor-admin"))
                    admin
                        .get("/api/admin/overview")
                        .json()
                        .get("awaitingLink")
                        .asInt() shouldBe 1
                    admin.post("/api/admin/users/activation-links", """{"userIds":["${user.id}"]}""").status shouldBe 200
                    backend().ensureByUsername("over-the-limit").status shouldBe 409
                } finally {
                    environment.entitle(acme, Plan.HUB)
                }
            }

            test("finds who has the username in any case, also blocked or managed by a directory, and says who was created") {
                val blocked = with(environment) { application.user(null, password = null, status = "BLOCKED", username = "Blocked-7") }
                backend().ensureByUsername("blocked-7").run {
                    status shouldBe 200
                    json().text("status") shouldBe "BLOCKED"
                }
                acme.acting { federation.assignmentsOf(blocked) } shouldHaveSize 1

                val directory = application.getBean(DirectoryService::class.java)
                val managed = acme.acting { directory.create("managed-7", DirectoryChange(), Actor.System).user.id }
                backend().ensureByUsername("MANAGED-7").status shouldBe 200
                acme.acting { federation.assignmentsOf(managed) } shouldHaveSize 1
            }
        }

        context("taking access away") {
            test("ends the assignment to this product alone, and a repeat writes nothing") {
                val notes = products.ready("Notes")
                val subject = backend(notes).ensure(email("leaver")).json().text("subject")
                backend().ensure(email("leaver")).status shouldBe 200
                val user = userOf(email("leaver")).id

                repeat(2) { backend(notes).remove(subject).status shouldBe 204 }

                acme.acting { federation.assignmentsOf(user) } shouldBe listOfNotNull(acme.acting { federation.runningProduct(wiki.id) })
                acme.acting { identity.user(user) }.shouldNotBeNull()
                audit(notes).count { it.action == "sp.user_unassigned" } shouldBe 1
                backend(notes).ensure(email("leaver")).json().text("subject") shouldBe subject
            }

            test("a subject of another product, the ID of the user and one of nobody answer 404") {
                val mail = products.ready("Mail")
                val subject = backend(mail).ensure(email("other-subject")).json().text("subject")

                listOf(subject, userOf(email("other-subject")).id.toString(), "nobody").forEach {
                    backend().remove(it).status shouldBe 404
                }

                acme.acting { federation.assignmentsOf(userOf(email("other-subject")).id) } shouldHaveSize 1
                audit(mail).filter { it.action == "sp.user_unassigned" }.shouldBeEmpty()
            }
        }

        test("the journal of the admin names the product, in the list and on the card of the user") {
            val named = products.ready("Handbook")
            backend(named).ensure(email("journaled"))
            val user = userOf(email("journaled")).id
            val (admin, id) = environment.signedIn(application, email("journal-admin"))

            val entries =
                admin
                    .get("/api/admin/audit?targetType=USER&targetId=$user")
                    .json()
                    .get("entries")
                    .values()
            val events =
                admin
                    .get("/api/admin/users/$user")
                    .json()
                    .get("events")
                    .values()

            (entries + events).forEach {
                it.text("actorType") shouldBe "PRODUCT"
                it.text("actorId") shouldBe named.id.toString()
                it.text("actorName") shouldBe "Handbook"
            }
            entries.size shouldBe 2
            admin.get("/api/admin/audit").body shouldContain "\"actorId\":\"$id\",\"actorName\":\"${email("journal-admin")}\""
        }
    })
