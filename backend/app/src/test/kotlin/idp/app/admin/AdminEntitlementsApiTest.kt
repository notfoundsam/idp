package idp.app.admin

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.text
import idp.audience.admin.application.query.GetEntitlements
import idp.audience.admin.application.query.GetEntitlementsHandler
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.util.UUID

private const val USERS = "/api/admin/users"
private const val POLICY = "/api/admin/policy"
private const val SPS = "/api/admin/service-providers"
private const val ENTITLEMENTS = "/api/admin/entitlements"
private const val IF_MATCH = "If-Match"
private const val ETAG = "ETag"
private const val FEATURE_REQUIRED = "access.feature_required"
private const val USER_LIMIT_REACHED = "user_limit_reached"
private const val FREE_LIMIT = 100
private const val SALES_CONTACT = "mailto:sales@acme.test"

/** An admin action and the status it answers when the tenant may take it. */
private class Action(
    val name: String,
    val succeeds: Int,
    val call: (Browser) -> Reply,
)

class AdminEntitlementsApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s", "--idp.sales-contact=$SALES_CONTACT")
        val acme = environment.acme
        val federation = application.getBean(FederationService::class.java)
        acme.acting { federation.createIdentity(acme.host) }

        afterTest {
            environment.entitle(acme, Plan.HUB)
            environment.resetPolicies()
        }

        afterSpec { application.close() }

        fun unique(name: String) = "$name-${UUID.randomUUID()}@${acme.host}"

        fun admin(name: String) = environment.signedIn(application, unique(name))

        fun member(status: String = "ACTIVE"): UUID =
            with(environment) { application.user(unique("member"), password = null, status = status, role = UserRole.USER) }

        fun memberWithoutEmail(status: String): UUID =
            with(environment) { application.user(email = null, password = null, status = status, username = "n-${UUID.randomUUID()}") }

        fun coAdmin(): UUID = with(environment) { application.user(unique("co-admin"), password = null, role = UserRole.TENANT_ADMIN) }

        fun roleOf(user: UUID) = acme.acting { application.getBean(IdentityService::class.java).user(user) }.shouldNotBeNull().role

        fun serviceProvider(): UUID =
            acme.acting {
                val metadata = TestSp("https://${UUID.randomUUID()}.example/saml").metadata().toByteArray()
                federation.registerServiceProvider("App", metadata, Actor.System)
            }

        fun assigned(): Pair<UUID, UUID> {
            val sp = serviceProvider()
            val user = member()
            acme.acting { federation.assign(sp, listOf(user), Actor.System) }
            return sp to user
        }

        fun audit(actor: UUID) = with(environment) { application.audit(acme) }.filter { it.actor == Actor.User(actor) }

        val paid =
            mapOf(
                Feature.CONSOLE_USERS to
                    listOf(
                        Action("invite", 201) { it.post(USERS, inviteBody(unique("invitee"), UserRole.USER)) },
                        Action("change a username", 204) { it.put("$USERS/${member()}/username", usernameBody("n-${UUID.randomUUID()}")) },
                        Action("make a user an admin", 204) { it.put("$USERS/${member()}/role", roleBody(UserRole.TENANT_ADMIN)) },
                        Action("assign to an SP", 204) { it.post("$SPS/${serviceProvider()}/users", usersBody(member())) },
                    ),
                Feature.CUSTOM_APPS to
                    listOf(
                        Action("register an SP", 201) {
                            val content = TestSp("https://${UUID.randomUUID()}.example/saml").metadata().toByteArray()
                            it.multipart(SPS, metadataForm("Registered", content))
                        },
                        Action("change the settings of an SP", 204) {
                            val sp = serviceProvider()
                            val etag = it.get("$SPS/$sp").header(ETAG).shouldNotBeNull()
                            it.put("$SPS/$sp/settings", spSettingsBody(attributes = listOf("EMAIL")), IF_MATCH, etag)
                        },
                    ),
                Feature.CUSTOM_POLICY to
                    listOf(
                        Action(
                            "save the policy",
                            204,
                        ) { it.put(POLICY, policyBody(idleSeconds = 900), IF_MATCH, it.get(POLICY).header(ETAG)!!) },
                    ),
            )

        fun Reply.refusedFor(feature: Feature) {
            status shouldBe 403
            json().text("error") shouldBe "feature_required"
            json().text("feature") shouldBe feature.name
        }

        context("on FREE") {
            test("each paid action is refused with the feature it needs, audited, and nothing else happens") {
                val (browser, admin) = admin("free-admin")
                environment.entitle(acme, Plan.FREE)
                val before = audit(admin).map { it.id }.toSet()

                paid.forEach { (feature, actions) ->
                    actions.forEach { action -> withClue(action.name) { action.call(browser).refusedFor(feature) } }
                }

                val recorded = audit(admin).filter { it.id !in before }
                recorded.filter { it.action != FEATURE_REQUIRED }.shouldBeEmpty()
                recorded.map { it.details?.get("feature") } shouldContainExactlyInAnyOrder
                    paid.flatMap { (feature, actions) -> actions.map { feature.name } }
            }

            test("every free action is taken") {
                val (browser, _) = admin("free-keeper")
                val target = member()
                val invited = member(status = "INVITED")
                val sp = serviceProvider()
                environment.entitle(acme, Plan.FREE)

                listOf(
                    Action("search", 200) { it.post("$USERS/search", searchBody("nobody@${acme.host}")) },
                    Action("read a user", 200) { it.get("$USERS/$target") },
                    Action("resend an invitation", 204) { it.post("$USERS/$invited/invitation") },
                    Action("issue activation links", 200) {
                        it.post("$USERS/activation-links", usersBody(memberWithoutEmail("INVITED"), memberWithoutEmail("INVITED")))
                    },
                    Action("issue a reset link", 200) { it.post("$USERS/${memberWithoutEmail("ACTIVE")}/reset-link") },
                    Action("block", 204) { it.post("$USERS/$target/block") },
                    Action("unblock", 204) { it.post("$USERS/$target/unblock") },
                    Action("reset MFA", 204) { it.post("$USERS/$target/mfa-reset") },
                    Action("end the sessions of a user", 204) { it.delete("$USERS/$target/sessions") },
                    Action("make an admin a user", 204) { it.put("$USERS/${coAdmin()}/role", roleBody(UserRole.USER)) },
                    Action("erase", 204) { it.delete("$USERS/$target") },
                    Action("read the journal", 200) { it.get("/api/admin/audit") },
                    Action("read the policy", 200) { it.get(POLICY) },
                    Action("reset the policy", 204) { it.post("$POLICY/reset", null, IF_MATCH, it.get(POLICY).header(ETAG)!!) },
                    Action("list the SPs", 200) { it.get(SPS) },
                    Action("read an SP", 200) { it.get("$SPS/$sp") },
                    Action("list the users of an SP", 200) { it.get("$SPS/$sp/users") },
                    Action("remove from an SP", 204) {
                        val (assignedTo, user) = assigned()
                        it.post("$SPS/$assignedTo/users/removal", usersBody(user))
                    },
                    Action("remove an SP", 204) { it.delete("$SPS/${serviceProvider()}") },
                    Action("list the signing keys", 200) { it.get("/api/admin/signing-keys") },
                    Action("start a key rotation", 201) { it.post("/api/admin/signing-keys/rotation") },
                    Action("complete a key rotation", 204) { it.post("/api/admin/signing-keys/rotation/completion") },
                    Action("end every session", 204) { it.delete("/api/admin/sessions") },
                ).forEach { action -> withClue(action.name) { action.call(browser).status shouldBe action.succeeds } }
            }

            test("an admin is made a user and it is audited, and the user is not made an admin again") {
                val (browser, admin) = admin("free-demoter")
                val target = coAdmin()
                environment.entitle(acme, Plan.FREE)

                browser.put("$USERS/$target/role", roleBody(UserRole.USER)).status shouldBe 204
                browser.put("$USERS/$target/role", roleBody(UserRole.TENANT_ADMIN)).refusedFor(Feature.CONSOLE_USERS)

                roleOf(target) shouldBe UserRole.USER
                audit(admin).filter { it.action == "user.role_changed" }.map { it.details } shouldBe
                    listOf(mapOf("from" to "TENANT_ADMIN", "to" to "USER"))
            }

            test("taking the admin role away still needs a fresh login") {
                val (browser, admin) = admin("aged-demoter")
                val target = coAdmin()
                environment.entitle(acme, Plan.FREE)
                environment.age(admin)

                val reply = browser.put("$USERS/$target/role", roleBody(UserRole.USER))

                reply.status shouldBe 403
                reply.json().text("error") shouldBe "reauthentication_required"
                roleOf(target) shouldBe UserRole.TENANT_ADMIN
            }
        }

        test("on HUB each paid action is taken") {
            val (browser, _) = admin("hub-admin")
            environment.entitle(acme, Plan.HUB)

            paid.values.flatten().forEach { action -> withClue(action.name) { action.call(browser).status shouldBe action.succeeds } }
        }

        test("an invitation into a group needs the groups beside the users") {
            val (browser, admin) = admin("group-invitation-admin")
            environment.entitle(acme, Plan.FREE, Feature.CONSOLE_USERS)
            val address = "ungrouped-${UUID.randomUUID()}@acme.test"

            browser.post(USERS, inviteBody(address, UserRole.USER, UUID.randomUUID())).refusedFor(Feature.GROUPS)
            browser.post(USERS, inviteBody(address, UserRole.USER)).status shouldBe 201

            with(environment) { application.audit() }
                .filter { it.actor == Actor.User(admin) }
                .map { it.action to it.details?.get("feature") } shouldContain ("access.feature_required" to "GROUPS")
        }

        test("a single grant on FREE opens its actions and no others") {
            val (browser, _) = admin("granted-admin")

            paid.keys.forEach { granted ->
                environment.entitle(acme, Plan.FREE, granted)
                paid.forEach { (feature, actions) ->
                    actions.forEach { action ->
                        withClue("$granted: ${action.name}") {
                            val reply = action.call(browser)
                            if (feature == granted) reply.status shouldBe action.succeeds else reply.refusedFor(feature)
                        }
                    }
                }
            }
        }

        test("are never reported without entitlements in the context, rather than reported as FREE") {
            val handler = GetEntitlementsHandler(application.getBean(IdentityService::class.java), SALES_CONTACT)

            shouldThrow<IllegalStateException> { acme.acting { handler.handle(GetEntitlements()) } }
        }

        context("the entitlements") {
            fun Reply.entitlements(): Triple<String, List<String>, Pair<Long?, Long>> {
                status shouldBe 200
                val body = json()
                val limit = body.get("limits").get("MAX_USERS")
                return Triple(
                    body.text("plan"),
                    body.get("features").toList().map { it.asText() },
                    (if (limit.isNull) null else limit.asLong()) to body.get("usage").get("MAX_USERS").asLong(),
                )
            }

            test("FREE gives no feature and 100 users, and every admin reads it without a refusal in the journal") {
                val (browser, admin) = admin("free-reader")
                environment.entitle(acme, Plan.FREE)

                browser.get(ENTITLEMENTS).entitlements() shouldBe
                    Triple("FREE", emptyList(), FREE_LIMIT.toLong() to environment.invitedOrActive())
                audit(admin).filter { it.action == FEATURE_REQUIRED }.shouldBeEmpty()
            }

            test("HUB gives every feature and no user limit") {
                val (browser, _) = admin("hub-reader")
                environment.entitle(acme, Plan.HUB)

                browser.get(ENTITLEMENTS).entitlements() shouldBe
                    Triple("HUB", Feature.entries.map { it.name }, null to environment.invitedOrActive())
            }

            test("a grant and an override show on top of the plan") {
                val (browser, _) = admin("granted-reader")
                environment.entitle(acme, Plan.FREE, Feature.CUSTOM_APPS, limits = mapOf(Limit.MAX_USERS to 5))

                browser.get(ENTITLEMENTS).entitlements() shouldBe
                    Triple("FREE", listOf(Feature.CUSTOM_APPS.name), 5L to environment.invitedOrActive())
            }

            test("the count leaves out blocked users") {
                val (browser, _) = admin("counting-reader")
                val target = member()
                val before =
                    browser
                        .get(ENTITLEMENTS)
                        .entitlements()
                        .third.second

                browser.post("$USERS/$target/block").status shouldBe 204

                browser
                    .get(ENTITLEMENTS)
                    .entitlements()
                    .third.second shouldBe before - 1
            }

            test("a user who is no admin is refused") {
                val (browser, _) = environment.signedIn(application, unique("reader"), role = UserRole.USER)

                browser.get(ENTITLEMENTS).status shouldBe 403
            }

            test("every plan carries the configured sales contact") {
                val (browser, _) = admin("sales-reader")

                Plan.entries.forEach { plan ->
                    environment.entitle(acme, plan)
                    withClue(plan) { browser.get(ENTITLEMENTS).json().text("salesContact") shouldBe SALES_CONTACT }
                }
            }

            test("a sales contact that is no https or mailto link stops the start") {
                val refusal = shouldThrowAny { environment.start("--idp.sales-contact=http://acme.test/sales").close() }

                generateSequence(refusal) { it.cause }.last().message shouldBe
                    "idp.sales-contact must be an https: or mailto: link, or blank for none: http://acme.test/sales"
            }
        }

        context("the user limit") {
            fun Reply.limitReached() {
                status shouldBe 409
                json().text("error") shouldBe USER_LIMIT_REACHED
            }

            fun full(
                plan: Plan = Plan.FREE,
                vararg grants: Feature,
            ) = environment.entitle(acme, plan, *grants, limits = mapOf(Limit.MAX_USERS to environment.invitedOrActive()))

            test("a full tenant refuses an invitation and creates nobody") {
                val (browser, _) = admin("full-inviter")
                full(Plan.FREE, Feature.CONSOLE_USERS)
                val before = environment.invitedOrActive()

                browser.post(USERS, inviteBody(unique("refused"), UserRole.USER)).limitReached()

                environment.invitedOrActive() shouldBe before
            }

            test("a full tenant refuses to unblock and the user stays blocked") {
                val (browser, _) = admin("full-unblocker")
                val blocked = member(status = "BLOCKED")
                full()

                browser.post("$USERS/$blocked/unblock").limitReached()

                acme.acting { application.getBean(IdentityService::class.java).user(blocked) }.shouldNotBeNull().status shouldBe
                    UserStatus.BLOCKED
            }

            test("blocking a user makes room for the next") {
                val (browser, _) = admin("full-blocker")
                val target = member()
                full(Plan.FREE, Feature.CONSOLE_USERS)

                browser.post(USERS, inviteBody(unique("waiting"), UserRole.USER)).limitReached()
                browser.post("$USERS/$target/block").status shouldBe 204
                browser.post(USERS, inviteBody(unique("admitted"), UserRole.USER)).status shouldBe 201
            }

            test("a raised limit lets the invitation in") {
                val (browser, _) = admin("raised-inviter")
                environment.entitle(
                    acme,
                    Plan.FREE,
                    Feature.CONSOLE_USERS,
                    limits = mapOf(Limit.MAX_USERS to environment.invitedOrActive() + 1),
                )

                browser.post(USERS, inviteBody(unique("raised"), UserRole.USER)).status shouldBe 201
                browser.post(USERS, inviteBody(unique("beyond"), UserRole.USER)).limitReached()
            }

            test("HUB invites and unblocks beyond the limit of FREE") {
                val (browser, _) = admin("hub-inviter")
                val blocked = member(status = "BLOCKED")
                environment.entitle(acme, Plan.HUB)
                val seeded =
                    environment.sql.queryForList(
                        "INSERT INTO ${acme.table("users")} (id, email_index, email_ciphertext, role, status) " +
                            "SELECT gen_random_uuid(), decode(md5(random()::text || g), 'hex'), decode('00', 'hex'), 'USER', 'ACTIVE' " +
                            "FROM generate_series(1, ?) g RETURNING id",
                        UUID::class.java,
                        FREE_LIMIT - environment.invitedOrActive(),
                    )
                try {
                    browser.post(USERS, inviteBody(unique("hub-invitee"), UserRole.USER)).status shouldBe 201
                    browser.post("$USERS/$blocked/unblock").status shouldBe 204
                } finally {
                    environment.sql.update(
                        "DELETE FROM ${acme.table("users")} WHERE id = ANY (?::uuid[])",
                        seeded.joinToString(",", "{", "}"),
                    )
                }
            }
        }

        test("a policy saved on HUB keeps applying after a downgrade until it is reset") {
            val (browser, admin) = admin("downgraded-admin")
            val saved =
                browser.put(
                    POLICY,
                    policyBody(idleSeconds = 300, absoluteSeconds = 600),
                    IF_MATCH,
                    browser.get(POLICY).header(ETAG)!!,
                )
            saved.status shouldBe 204
            environment.entitle(acme, Plan.FREE)
            val outlived = environment.signedIn(application, unique("outlived"), role = UserRole.USER)
            environment.age(outlived.user)

            outlived.browser.get("/api/account/factors").status shouldBe 401
            browser
                .get(POLICY)
                .json()
                .get("sessionAbsoluteSeconds")
                .asLong() shouldBe 600
            browser.put(POLICY, policyBody(), IF_MATCH, saved.header(ETAG)!!).refusedFor(Feature.CUSTOM_POLICY)

            browser.post("$POLICY/reset", null, IF_MATCH, saved.header(ETAG)!!).status shouldBe 204

            browser.get(POLICY).json().run {
                get("mfaForUsers").asBoolean() shouldBe true
                get("sessionIdleSeconds").asLong() shouldBe 1800
                get("sessionAbsoluteSeconds").asLong() shouldBe 43200
            }
            audit(admin).first { it.action == "policy.changed" }.details shouldBe
                mapOf("mfa_for_users" to "true", "session_idle_seconds" to "1800", "session_absolute_seconds" to "43200")
        }
    })
