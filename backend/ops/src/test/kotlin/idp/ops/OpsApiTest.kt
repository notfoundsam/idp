package idp.ops

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.command.ApproveRequest
import idp.audience.operator.application.command.BreakGlassAddOperator
import idp.audience.operator.application.command.BreakGlassGrantApprover
import idp.audience.operator.application.command.CancelRequest
import idp.audience.operator.application.command.RejectRequest
import idp.audience.operator.application.command.RequestEntitlements
import idp.audience.operator.application.command.SubmitTenantRequest
import idp.audience.operator.application.command.VetoRequest
import idp.audience.operator.application.query.GetRequest
import idp.audience.operator.application.query.ListRequests
import idp.audience.operator.application.query.RequestResponse
import idp.operators.application.ApprovalRules
import idp.operators.application.BreakGlassNotNeeded
import idp.operators.application.ScheduledChangeOutcome
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.ScheduledRequestOutcome
import idp.tenancy.application.TenancyEvents
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.boot.runApplication
import tools.jackson.databind.JsonNode
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val THIRD_OPERATOR = "third@platform.example"

class OpsApiTest :
    FunSpec({
        val environment = OpsEnvironment()
        val application = runApplication<OpsApplication>(*environment.arguments)
        val port = application.environment.getProperty("local.server.port")
        val api = environment.signedIn(port, OPERATOR_EMAIL, OPERATOR_NAME)
        val approver = environment.signedIn(port, APPROVER_EMAIL, APPROVER_NAME)
        val sql = environment.sql
        val cli = Principal(Actor.Operator("cli"), OperatorSecurityConfig.OPERATOR_CLI)

        afterSpec { application.close() }

        beforeTest {
            sql.update("DELETE FROM platform.operator_audit")
        }

        fun activate(tenant: UUID) {
            sql.update(
                "UPDATE platform.tenants SET status = 'ACTIVE', kek_uri = 'hcvault://tenant', version = version + 1 WHERE id = ?",
                tenant,
            )
        }

        fun created(subdomain: String? = null): UUID = api.createTenant(approver, subdomain)

        fun activeTenant(): UUID = created().also(::activate)

        fun tenantJson(tenant: UUID) = api.get("/api/tenants/$tenant").json()

        fun requestJson(request: UUID) = api.get("/api/requests/$request").json()

        fun statusOf(tenant: UUID) = tenantJson(tenant).get("status").asString()

        fun requestStatusOf(request: UUID) = requestJson(request).get("status").asString()

        fun requestTenant(body: String) = api.post("/api/requests/tenants", body)

        fun requestEntitlements(
            tenant: UUID,
            body: String,
            client: OpsClient = api,
        ) = client.post("/api/tenants/$tenant/requests/entitlements", body)

        fun requestReinvite(
            tenant: UUID,
            contact: String = CONTACT,
        ) = api.post("/api/tenants/$tenant/requests/admin-reinvite", """{"contact":"$contact"}""")

        fun idOf(response: OpsResponse): UUID {
            response.status shouldBe 201
            return UUID.fromString(response.json().get("id").asString())
        }

        fun names(node: JsonNode) = node.values().map { it.asString() }

        fun submitChange(client: OpsClient): String {
            val name = "ida-${UUID.randomUUID()}"
            val body = """{"kind":"ADD","displayName":"$name","email":"$name@platform.example"}"""
            return idOf(client.post("/api/operator-changes", body)).toString()
        }

        fun tenantCount() = sql.queryForObject("SELECT count(*) FROM platform.tenants", Int::class.java)

        context("tenant requests") {
            test("a request waits without a tenant and shows the domain of its contact alone") {
                val before = tenantCount()

                val id = api.submit()

                requestJson(id).run {
                    get("kind").asString() shouldBe "CREATE"
                    get("status").asString() shouldBe "PENDING"
                    get("author").asString() shouldBe api.operator.toString()
                    get("authorName").asString() shouldBe OPERATOR_NAME
                    get("tenantId").isNull shouldBe true
                    get("companyName").asString() shouldBe "Acme"
                    get("subdomain").asString() shouldContain "t-"
                    get("contactMask").asString() shouldBe REQUEST_MASK
                    get("from").isNull shouldBe true
                    get("to").get("plan").asString() shouldBe "FREE"
                    get("approvals").isEmpty shouldBe true
                    get("requiredApprovals").asInt() shouldBe 1
                    get("decidedBy").isNull shouldBe true
                }
                api.get("/api/requests/$id").body shouldNotContain CONTACT
                tenantCount() shouldBe before
            }

            test("the approval of another operator creates the tenant and leads to the provisioning event") {
                val id = api.submit()

                approver.post("/api/requests/$id/approve").status shouldBe 204

                val tenant = api.tenantOf(id)
                statusOf(tenant) shouldBe TenantStatus.APPROVED.name
                environment.events(tenant).shouldContainExactly(TenancyEvents.APPROVED)
                requestJson(id).run {
                    get("status").asString() shouldBe "APPROVED"
                    get("decidedBy").asString() shouldBe approver.operator.toString()
                    get("decidedByName").asString() shouldBe APPROVER_NAME
                    get("approvals").single().get("operator").asString() shouldBe approver.operator.toString()
                    get("approvals").single().get("operatorName").asString() shouldBe APPROVER_NAME
                }
            }

            test("the plan, grants, overrides, customer reference and chosen subdomain of a request apply on approval") {
                val id =
                    idOf(
                        requestTenant(
                            """
                            {"companyName":"Globex","customerRef":"CRM-42","subdomain":"globex","contact":"$CONTACT","plan":"FREE",
                             "grants":["GROUPS","CUSTOM_SUBDOMAIN"],"overrides":{"MAX_USERS":5}}
                            """,
                        ),
                    )

                approver.approve(id)

                requestJson(id).run {
                    get("customerRef").asString() shouldBe "CRM-42"
                    get("subdomain").asString() shouldBe "globex"
                    names(get("to").get("grants")) shouldBe listOf("GROUPS", "CUSTOM_SUBDOMAIN")
                    get("to").get("overrides").get("MAX_USERS").asLong() shouldBe 5
                }
                tenantJson(api.tenantOf(id)).run {
                    get("name").asString() shouldBe "Globex"
                    get("plan").asString() shouldBe "FREE"
                    names(get("grants")) shouldBe listOf("GROUPS", "CUSTOM_SUBDOMAIN")
                    get("overrides").get("MAX_USERS").asLong() shouldBe 5
                }
            }

            test("the author can neither approve nor reject their own request") {
                val id = api.submit()

                api.post("/api/requests/$id/approve").status shouldBe 422
                api.post("/api/requests/$id/reject", """{"reason":"mine"}""").status shouldBe 422

                requestStatusOf(id) shouldBe "PENDING"
                requestJson(id).get("approvals").isEmpty shouldBe true
            }

            test("a decided request refuses approval, rejection and cancellation") {
                val id = api.submit()
                approver.approve(id)

                approver.post("/api/requests/$id/approve").status shouldBe 422
                approver.post("/api/requests/$id/reject", """{"reason":"late"}""").status shouldBe 422
                api.post("/api/requests/$id/cancel").status shouldBe 422

                environment.events(api.tenantOf(id)).shouldContainExactly(TenancyEvents.APPROVED)
            }

            test("a rejection needs a reason, which the request keeps, and leaves no tenant behind") {
                val before = tenantCount()
                val id = api.submit()

                approver.post("/api/requests/$id/reject", "{}").status shouldBe 400
                approver.post("/api/requests/$id/reject", """{"reason":"   "}""").status shouldBe 422
                approver.post("/api/requests/$id/reject", """{"reason":"${"x".repeat(501)}"}""").status shouldBe 422
                approver.post("/api/requests/$id/reject", """{"reason":"no contract yet"}""").status shouldBe 204

                requestJson(id).run {
                    get("status").asString() shouldBe "REJECTED"
                    get("reason").asString() shouldBe "no contract yet"
                    get("decidedBy").asString() shouldBe approver.operator.toString()
                    get("tenantId").isNull shouldBe true
                }
                tenantCount() shouldBe before
            }

            test("only the author cancels") {
                val id = api.submit()

                approver.post("/api/requests/$id/cancel").status shouldBe 422
                api.post("/api/requests/$id/cancel").status shouldBe 204

                requestStatusOf(id) shouldBe "CANCELLED"
                approver.post("/api/requests/$id/approve").status shouldBe 422
            }

            test("a chosen subdomain needs CUSTOM_SUBDOMAIN, which in turn needs one") {
                requestTenant("""{"companyName":"Acme","subdomain":"chosen","contact":"$CONTACT","plan":"FREE"}""").status shouldBe 422
                requestTenant("""{"companyName":"Acme","contact":"$CONTACT","plan":"HUB"}""").status shouldBe 422
                idOf(requestTenant("""{"companyName":"Acme","subdomain":"chosen-hub","contact":"$CONTACT","plan":"HUB"}"""))
            }

            test("a subdomain taken by a tenant or a waiting request answers 422") {
                created("taken")
                api.submit("waiting")

                listOf("taken", "waiting", "INVALID!", "t-reserved", "admin").forEach {
                    requestTenant("""{"companyName":"Acme","subdomain":"$it","contact":"$CONTACT","plan":"HUB"}""").status shouldBe 422
                }
            }

            test("the subdomain taken before the last approval fails it and leaves the request waiting") {
                val id = api.submit("raced")
                val other = UUID.randomUUID()
                sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'other', 'APPROVED')", other)
                sql.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES ('raced.idp.test', ?)", other)

                approver.post("/api/requests/$id/approve").status shouldBe 422

                requestStatusOf(id) shouldBe "PENDING"
                requestJson(id).get("approvals").isEmpty shouldBe true
                environment.audit().map { it["action"] } shouldNotContain "tenant.request_approved"
            }

            test("invalid fields answer 422") {
                listOf(
                    """{"companyName":"   ","contact":"$CONTACT","plan":"FREE"}""",
                    """{"companyName":"${"A".repeat(201)}","contact":"$CONTACT","plan":"FREE"}""",
                    """{"companyName":"Acme","customerRef":"${"r".repeat(101)}","contact":"$CONTACT","plan":"FREE"}""",
                    """{"companyName":"Acme","contact":"nonsense","plan":"FREE"}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"HUB","subdomain":"hub","grants":["GROUPS"]}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","overrides":{"MAX_USERS":-1}}""",
                ).map { requestTenant(it).status } shouldBe List(6) { 422 }
            }

            test("a malformed body or an unknown plan, feature or limit answers 400") {
                listOf(
                    """{"contact":"$CONTACT","plan":"FREE"}""",
                    """{"companyName":"Acme","plan":"FREE"}""",
                    """{"companyName":"Acme","contact":"$CONTACT"}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"GOLD"}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","grants":["TELEPATHY"]}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","overrides":{"MAX_SEATS":5}}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","overrides":{"MAX_USERS":"many"}}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","extra":true}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","grants":[null]}""",
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","overrides":{"MAX_USERS":null}}""",
                ).map { requestTenant(it).status } shouldBe List(10) { 400 }
            }
        }

        context("entitlement requests") {
            test("an approved request moves the tenant to its target and records each change") {
                val tenant = activeTenant()

                val id = idOf(requestEntitlements(tenant, """{"plan":"HUB","overrides":{"MAX_USERS":500}}"""))

                requestJson(id).run {
                    get("kind").asString() shouldBe "ENTITLEMENTS"
                    get("tenantId").asString() shouldBe tenant.toString()
                    get("from").get("plan").asString() shouldBe "FREE"
                    get("to").get("plan").asString() shouldBe "HUB"
                    get("contactMask").isNull shouldBe true
                }
                tenantJson(tenant).get("plan").asString() shouldBe "FREE"
                sql.update("DELETE FROM platform.operator_audit")

                approver.approve(id)

                tenantJson(tenant).run {
                    get("plan").asString() shouldBe "HUB"
                    get("overrides").get("MAX_USERS").asLong() shouldBe 500
                    names(get("entitlements").get("features")) shouldBe Feature.entries.map { it.name }
                }
                environment.events(tenant).last() shouldBe TenancyEvents.ENTITLEMENTS_CHANGED
                val records = environment.audit()
                records.map { it["action"] }.shouldContainExactlyInAnyOrder(
                    "tenant.request_approved",
                    "tenant.plan_changed",
                    "tenant.limit_overridden",
                )
                records.forEach {
                    it["actor"] shouldBe approver.operator.toString()
                    it["tenant_id"] shouldBe tenant
                }
                records.filter { it["action"] != "tenant.request_approved" }.forEach {
                    it["details"].toString() shouldContain "\"request_id\": \"$id\""
                    it["details"].toString() shouldContain "\"author\": \"${api.operator}\""
                }
            }

            test("a suspended tenant takes a request") {
                val tenant = activeTenant()
                api.post("/api/tenants/$tenant/suspend")

                approver.approve(idOf(requestEntitlements(tenant, """{"plan":"HUB"}""")))

                tenantJson(tenant).get("plan").asString() shouldBe "HUB"
            }

            test("a second waiting request of the tenant answers 409") {
                val tenant = activeTenant()
                idOf(requestEntitlements(tenant, """{"plan":"HUB"}"""))

                requestEntitlements(tenant, """{"plan":"FREE","grants":["GROUPS"]}""", approver).status shouldBe 409
            }

            test("a request whose tenant changed in between answers 409 on approval and changes nothing") {
                val tenant = activeTenant()
                val id = idOf(requestEntitlements(tenant, """{"plan":"FREE","grants":["GROUPS"]}"""))
                sql.update("UPDATE platform.tenants SET plan = 'HUB', version = version + 1 WHERE id = ?", tenant)
                sql.update("DELETE FROM platform.operator_audit")

                approver.post("/api/requests/$id/approve").status shouldBe 409

                requestStatusOf(id) shouldBe "PENDING"
                tenantJson(tenant).get("grants").isEmpty shouldBe true
                environment.audit().map { it["action"] } shouldNotContain "tenant.request_approved"
            }

            test("a request that changes nothing, grants a feature of the plan or lowers a limit below zero answers 422") {
                val tenant = activeTenant()

                listOf(
                    """{"plan":"FREE"}""",
                    """{"plan":"HUB","grants":["GROUPS"]}""",
                    """{"plan":"FREE","overrides":{"MAX_USERS":-1}}""",
                ).map { requestEntitlements(tenant, it).status } shouldBe List(3) { 422 }
            }

            test("a tenant that is neither active nor suspended and an unknown one are refused") {
                requestEntitlements(created(), """{"plan":"HUB"}""").status shouldBe 422
                requestEntitlements(UUID.randomUUID(), """{"plan":"HUB"}""").status shouldBe 404
            }

            test("an unknown plan, feature or limit and a malformed body answer 400") {
                val tenant = activeTenant()

                listOf(
                    """{"plan":"GOLD"}""",
                    """{"plan":"hub"}""",
                    "{}",
                    """{"plan":"HUB","grants":["TELEPATHY"]}""",
                    """{"plan":"HUB","overrides":{"MAX_SEATS":5}}""",
                    """{"plan":"HUB","overrides":{"MAX_USERS":"many"}}""",
                    """{"plan":"HUB","overrides":{"MAX_USERS":99999999999999999999}}""",
                    """{"plan":"HUB","grants":[null]}""",
                    """{"plan":"HUB","overrides":{"MAX_USERS":null}}""",
                ).map { requestEntitlements(tenant, it).status } shouldBe List(9) { 400 }
                environment.events(tenant).shouldContainExactly(TenancyEvents.APPROVED)
            }
        }

        context("re-invite requests") {
            fun veto(
                id: UUID,
                reason: String = "wrong address",
                client: OpsClient = api,
            ) = client.post("/api/requests/$id/veto", """{"reason":"$reason"}""")

            fun scheduled(tenant: UUID = activeTenant()): UUID = idOf(requestReinvite(tenant)).also { approver.approve(it) }

            test("the last approval schedules it, and worker hands the sealed address on under the request id once due") {
                val tenant = activeTenant()

                val id = idOf(requestReinvite(tenant))

                requestJson(id).run {
                    get("kind").asString() shouldBe "REINVITE"
                    get("contactMask").asString() shouldBe REQUEST_MASK
                    get("effectiveAt").isNull shouldBe true
                }
                environment.events(id).shouldBeEmpty()

                approver.approve(id)

                requestJson(id).run {
                    get("status").asString() shouldBe "SCHEDULED"
                    Instant.parse(get("effectiveAt").asString()) shouldBe Instant.parse(get("decidedAt").asString()).plus(CHANGE_DELAY)
                    get("decidedBy").asString() shouldBe approver.operator.toString()
                    get("contactMask").asString() shouldBe REQUEST_MASK
                    get("approvals").size() shouldBe 1
                }
                environment.events(id).shouldContainExactlyInAnyOrder(TenancyEvents.REQUEST_DUE, TenancyEvents.REQUEST_ALERT)
                environment.audit().map { it["action"] } shouldContain "tenant_request.scheduled"
                api
                    .get("/api/requests?status=SCHEDULED")
                    .json()
                    .get("requests")
                    .values()
                    .map { it.get("id").asString() } shouldContain "$id"

                environment.applyDueRequest(id) shouldBe ScheduledRequestOutcome.APPLIED

                requestStatusOf(id) shouldBe "APPROVED"
                environment
                    .events(
                        id,
                    ).shouldContainExactlyInAnyOrder(
                        TenancyEvents.REQUEST_DUE,
                        TenancyEvents.REQUEST_ALERT,
                        TenancyEvents.ADMIN_REINVITE_REQUESTED,
                        TenancyEvents.REQUEST_ALERT,
                    )
                environment.audit().map { it["action"] } shouldContain TenancyEvents.ADMIN_REINVITE_REQUESTED
                environment.audit().toString() shouldNotContain CONTACT
            }

            test("any operator vetoes a scheduled request: the answer shows who and why, the contact goes, the journal keeps no reason") {
                val id = scheduled()

                veto(id, "  wrong address ").status shouldBe 204

                requestJson(id).run {
                    get("status").asString() shouldBe "VETOED"
                    get("vetoedBy").asString() shouldBe api.operator.toString()
                    get("vetoedByName").asString() shouldBe OPERATOR_NAME
                    get("vetoedAt").isNull shouldBe false
                    get("vetoReason").asString() shouldBe "wrong address"
                    get("decidedBy").asString() shouldBe approver.operator.toString()
                    get("contactMask").isNull shouldBe true
                }
                environment.audit().map { it["action"] } shouldContain "tenant_request.vetoed"
                environment.audit().toString() shouldNotContain "wrong address"
                environment.deliverDueRequest(id, 1) shouldBe ScheduledRequestOutcome.SKIPPED
                environment
                    .events(
                        id,
                    ).shouldContainExactlyInAnyOrder(TenancyEvents.REQUEST_DUE, TenancyEvents.REQUEST_ALERT, TenancyEvents.REQUEST_ALERT)
            }

            test("a veto of a request that is not scheduled, after the apply too, is 409, of an unknown one 404, a bad reason 422") {
                val pending = idOf(requestReinvite(activeTenant()))
                val applied = scheduled().also { environment.applyDueRequest(it) }
                val vetoed = scheduled().also { veto(it).status shouldBe 204 }
                val scheduled = scheduled()

                listOf(pending, applied, vetoed, api.submit()).forEach { veto(it).status shouldBe 409 }
                veto(UUID.randomUUID()).status shouldBe 404
                veto(scheduled, " ").status shouldBe 422
                veto(scheduled, "r".repeat(501)).status shouldBe 422
                api.post("/api/requests/$scheduled/veto", "{}").status shouldBe 400
                requestStatusOf(pending) shouldBe "PENDING"
                requestStatusOf(applied) shouldBe "APPROVED"
                requestStatusOf(scheduled) shouldBe "SCHEDULED"
            }

            test("approvals voided meanwhile fail it at its time, and the answer says why") {
                val id = scheduled()
                val since =
                    sql.queryForObject(
                        "SELECT approver_since FROM platform.operators WHERE id = ?",
                        Timestamp::class.java,
                        approver.operator,
                    )
                sql.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?", approver.operator)

                try {
                    environment.applyDueRequest(id) shouldBe ScheduledRequestOutcome.FAILED
                } finally {
                    sql.update("UPDATE platform.operators SET approver = true, approver_since = ? WHERE id = ?", since, approver.operator)
                }

                requestJson(id).run {
                    get("status").asString() shouldBe "FAILED"
                    get("failure").asString() shouldBe "Request $id holds 0 of the 1 approvals it needs"
                    get("contactMask").isNull shouldBe true
                }
                environment.audit().map { it["action"] } shouldContain "tenant_request.failed"
                environment
                    .events(
                        id,
                    ).shouldContainExactlyInAnyOrder(TenancyEvents.REQUEST_DUE, TenancyEvents.REQUEST_ALERT, TenancyEvents.REQUEST_ALERT)
            }

            test("a tenant suspended meanwhile fails it") {
                val tenant = activeTenant()
                val id = scheduled(tenant)
                api.post("/api/tenants/$tenant/suspend").status shouldBe 204

                environment.applyDueRequest(id) shouldBe ScheduledRequestOutcome.FAILED

                requestJson(id).get("failure").asString() shouldBe "A tenant in SUSPENDED takes no new admin"
            }

            test("several requests of one tenant may wait at once") {
                val tenant = activeTenant()

                idOf(requestReinvite(tenant))
                idOf(requestReinvite(tenant))
            }

            test("an inactive or unknown tenant and a bad address are refused") {
                val tenant = activeTenant()

                requestReinvite(created()).status shouldBe 422
                requestReinvite(tenant, "nonsense").status shouldBe 422
                api.post("/api/tenants/$tenant/requests/admin-reinvite", "{}").status shouldBe 400
                requestReinvite(UUID.randomUUID()).status shouldBe 404
            }
        }

        context("approvals") {
            val two = OpsEnvironment()
            val strict = runApplication<OpsApplication>(*two.arguments, "--OPS_REQUIRED_APPROVALS=2")
            val strictPort = strict.environment.getProperty("local.server.port")
            val author = two.signedIn(strictPort, OPERATOR_EMAIL, OPERATOR_NAME)
            val first = two.signedIn(strictPort, APPROVER_EMAIL, APPROVER_NAME)
            val second = two.signedIn(strictPort, THIRD_OPERATOR, THIRD_OPERATOR)

            afterSpec { strict.close() }

            test("the setting asks for two operators other than the author, each approving once") {
                val id = author.submit()

                first.post("/api/requests/$id/approve").status shouldBe 204
                first.post("/api/requests/$id/approve").status shouldBe 422
                author.get("/api/requests/$id").json().run {
                    get("status").asString() shouldBe "PENDING"
                    get("requiredApprovals").asInt() shouldBe 2
                    get("approvals").single().get("operator").asString() shouldBe first.operator.toString()
                }

                second.post("/api/requests/$id/approve").status shouldBe 204

                author.get("/api/requests/$id").json().run {
                    get("status").asString() shouldBe "APPROVED"
                    get("approvals").values().map { it.get("operatorName").asString() } shouldBe listOf(APPROVER_NAME, THIRD_OPERATOR)
                    get("decidedBy").asString() shouldBe second.operator.toString()
                }
                two.audit().map { it["action"].toString() }.filter { it.startsWith("tenant.") }.shouldContainExactlyInAnyOrder(
                    "tenant.request_submitted",
                    "tenant.request_approved",
                    "tenant.request_approved",
                    "tenant.approved",
                )
            }

            test("an approval by an operator removed since no longer counts, and a waiting request no longer shows it") {
                val leaving = two.signedIn(strictPort, "leaving-${UUID.randomUUID()}@platform.example")
                val id = author.submit()
                leaving.approve(id)
                two.removeDirectly(leaving.operator)

                author
                    .get("/api/requests/$id")
                    .json()
                    .get("approvals")
                    .isEmpty shouldBe true
                first.approve(id)
                author.get("/api/requests/$id").json().run {
                    get("status").asString() shouldBe "PENDING"
                    get("approvals").values().map { it.get("operator").asString() } shouldBe listOf(first.operator.toString())
                }
                second.approve(id)

                author.get("/api/requests/$id").json().run {
                    get("status").asString() shouldBe "APPROVED"
                    get("approvals").size() shouldBe 3
                    get("approvals")
                        .values()
                        .first()
                        .get("operatorName")
                        .asString() shouldContain "(removed)"
                }
            }

            test("an approval made before its operator was re-enrolled stays void once it enrolled again, and it approves anew") {
                val leaving = two.signedIn(strictPort)
                val id = author.submit()
                leaving.approve(id)
                two.reenrol(leaving.operator)
                val returning = OpsClient(strictPort)
                returning.enrol(two.anotherLink(leaving.operator)).status shouldBe 204
                returning.login().status shouldBe 200

                author
                    .get("/api/requests/$id")
                    .json()
                    .get("approvals")
                    .isEmpty shouldBe true
                first.approve(id)
                author
                    .get("/api/requests/$id")
                    .json()
                    .get("status")
                    .asString() shouldBe "PENDING"
                returning.approve(id)

                author.get("/api/requests/$id").json().run {
                    get("status").asString() shouldBe "APPROVED"
                    get("approvals").values().map { it.get("operator").asString() } shouldBe
                        listOf(first.operator, returning.operator).map(UUID::toString)
                }
            }

            test("an operator who is no approver submits and rejects, but its approval answers 403 and stores nothing") {
                val bystander = two.signedIn(strictPort, approver = false)
                val id = author.submit()
                two.sql.update("DELETE FROM platform.operator_audit")

                val refused = bystander.post("/api/requests/$id/approve")

                refused.status shouldBe 403
                refused.json().get("error").asString() shouldBe "approver_required"
                author
                    .get("/api/requests/$id")
                    .json()
                    .get("approvals")
                    .isEmpty shouldBe true
                two.audit().map { it["action"].toString() } shouldBe listOf("access.approver_required")
                two.audit().single()["actor"] shouldBe bystander.operator.toString()
                bystander.submit()
                bystander.post("/api/requests/$id/reject", """{"reason":"duplicate customer"}""").status shouldBe 204
            }

            test("an approval stops counting once its operator is no approver, and counts again only when given after the flag") {
                val leaving = two.signedIn(strictPort)
                val id = author.submit()
                leaving.approve(id)
                two.revokeApprover(leaving.operator)

                author
                    .get("/api/requests/$id")
                    .json()
                    .get("approvals")
                    .isEmpty shouldBe true
                leaving.post("/api/requests/$id/approve").status shouldBe 403
                two.grantApprover(leaving.operator)
                first.approve(id)
                author.get("/api/requests/$id").json().run {
                    get("status").asString() shouldBe "PENDING"
                    get("approvals").values().map { it.get("operator").asString() } shouldBe listOf(first.operator.toString())
                }
                leaving.approve(id)

                author.get("/api/requests/$id").json().run {
                    get("status").asString() shouldBe "APPROVED"
                    get("approvals").values().map { it.get("operator").asString() } shouldBe
                        listOf(first.operator, leaving.operator).map(UUID::toString)
                }
            }

            test("the break-glass grant of an approver counts against two approvals") {
                val bus = strict.getBean(CommandBus::class.java)
                val bystander = two.invite("bystander-${UUID.randomUUID()}@$OPERATOR_DOMAIN", approver = false).id

                shouldThrow<BreakGlassNotNeeded> {
                    SecurityContext.with(cli) { bus.dispatch(BreakGlassGrantApprover(bystander)) }
                }.message shouldContain "approvers can already log in or enrol, enough for 2 approvals"
            }

            test("an approval whose session ends while it waits for the row of its operator answers 401 and stores nothing") {
                val id = author.submit()
                val leaving = two.signedIn(strictPort)

                two.whileSessionsEnd(leaving.operator) { leaving.post("/api/requests/$id/approve") }.status shouldBe 401

                two.sql.queryForObject(
                    "SELECT count(*) FROM platform.tenant_request_approvals WHERE request_id = ?",
                    Int::class.java,
                    id,
                ) shouldBe 0
            }

            test("so does an approval of an operator change") {
                val change =
                    author
                        .post("/api/operator-changes", """{"kind":"ADD","displayName":"Ida","email":"ida@platform.example"}""")
                        .json()
                        .get("id")
                        .asString()
                val leaving = two.signedIn(strictPort)

                two.whileSessionsEnd(leaving.operator) { leaving.post("/api/operator-changes/$change/approve") }.status shouldBe 401

                two.sql.queryForObject(
                    "SELECT count(*) FROM platform.operator_change_approvals WHERE change_id = ?::uuid",
                    Int::class.java,
                    change,
                ) shouldBe 0
            }

            test("an operator change asks for two operators other than its author and its target") {
                val id =
                    author
                        .post("/api/operator-changes", """{"kind":"ADD","displayName":"Grace","email":"grace@platform.example"}""")
                        .json()
                        .get("id")
                        .asString()

                first.post("/api/operator-changes/$id/approve").status shouldBe 204
                author.get("/api/operator-changes/$id").json().run {
                    get("status").asString() shouldBe "PENDING"
                    get("requiredApprovals").asInt() shouldBe 2
                }
                author
                    .get("/api/operator-changes?status=PENDING")
                    .json()
                    .get("changes")
                    .values()
                    .single { it.get("id").asString() == id }
                    .get("requiredApprovals")
                    .asInt() shouldBe 2
                second.post("/api/operator-changes/$id/approve").status shouldBe 204
                two.applyDue(UUID.fromString(id), ApprovalRules(2, 5, Duration.ofDays(30))) shouldBe ScheduledChangeOutcome.APPLIED

                author
                    .get("/api/operator-changes/$id")
                    .json()
                    .get("status")
                    .asString() shouldBe "APPROVED"
            }

            test("the break-glass counts against two approvals") {
                val bus = strict.getBean(CommandBus::class.java)

                shouldThrow<BreakGlassNotNeeded> {
                    SecurityContext.with(cli) { bus.dispatch(BreakGlassAddOperator("Hedy", "hedy@platform.example")) }
                }.message shouldContain "enough for 2 approvals"
            }

            test("an operator who approved may still reject, as any operator but the author") {
                val id = author.submit()
                first.approve(id)

                author.post("/api/requests/$id/reject", """{"reason":"duplicate customer"}""").status shouldBe 422
                first.post("/api/requests/$id/reject", """{"reason":"duplicate customer"}""").status shouldBe 204

                author
                    .get("/api/requests/$id")
                    .json()
                    .get("status")
                    .asString() shouldBe "REJECTED"
            }

            test("an approval that finds the version moved answers 409 and changes nothing") {
                val id = author.submit()
                two.sql.update(
                    """
                    CREATE FUNCTION platform.skip_request_update() RETURNS trigger LANGUAGE plpgsql AS
                    $$ BEGIN RETURN NULL; END $$
                    """,
                )
                two.sql.update(
                    "CREATE TRIGGER skip_request_update BEFORE UPDATE ON platform.tenant_requests " +
                        "FOR EACH ROW EXECUTE FUNCTION platform.skip_request_update()",
                )

                try {
                    first.post("/api/requests/$id/approve").status shouldBe 409
                } finally {
                    two.sql.update("DROP FUNCTION platform.skip_request_update CASCADE")
                }
                author
                    .get("/api/requests/$id")
                    .json()
                    .get("approvals")
                    .isEmpty shouldBe true
                first.post("/api/requests/$id/approve").status shouldBe 204
            }
        }

        context("a session that ends while a write waits for the row of its operator") {
            val tenant = activeTenant()
            val writes: Map<String, (OpsClient) -> () -> OpsResponse> =
                mapOf(
                    "a tenant request" to { client ->
                        { client.post("/api/requests/tenants", """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE"}""") }
                    },
                    "an entitlements request" to { client -> { requestEntitlements(tenant, """{"plan":"HUB"}""", client) } },
                    "a re-invite request" to { client ->
                        { client.post("/api/tenants/$tenant/requests/admin-reinvite", """{"contact":"$CONTACT"}""") }
                    },
                    "a rejection of a request" to { client ->
                        val id = api.submit()
                        val reject: () -> OpsResponse = { client.post("/api/requests/$id/reject", """{"reason":"no"}""") }
                        reject
                    },
                    "a cancellation of a request" to { client ->
                        val id = client.submit()
                        val cancel: () -> OpsResponse = { client.post("/api/requests/$id/cancel") }
                        cancel
                    },
                    "a suspension" to { client -> { client.post("/api/tenants/$tenant/suspend") } },
                    "a resumption" to { client -> { client.post("/api/tenants/$tenant/resume") } },
                    "an offboarding" to { client -> { client.post("/api/tenants/$tenant/offboarding") } },
                    "a cancelled offboarding" to { client -> { client.delete("/api/tenants/$tenant/offboarding") } },
                    "an operator change" to { client ->
                        { client.post("/api/operator-changes", """{"kind":"ADD","displayName":"Ivo","email":"ivo@platform.example"}""") }
                    },
                    "a rejection of an operator change" to { client ->
                        val id = submitChange(api)
                        val reject: () -> OpsResponse = { client.post("/api/operator-changes/$id/reject", """{"reason":"no"}""") }
                        reject
                    },
                    "a cancellation of an operator change" to { client ->
                        val id = submitChange(client)
                        val cancel: () -> OpsResponse = { client.post("/api/operator-changes/$id/cancel") }
                        cancel
                    },
                )

            writes.forEach { (write, prepared) ->
                test("$write answers 401") {
                    val leaving = environment.signedIn(port)
                    val call = prepared(leaving)

                    environment.whileSessionsEnd(leaving.operator, call).status shouldBe 401

                    statusOf(tenant) shouldBe TenantStatus.ACTIVE.name
                }
            }
        }

        context("listing") {
            test("lists the newest first, of one status or of all") {
                val waiting = api.submit()
                val cancelled = api.submit().also { api.post("/api/requests/$it/cancel") }
                val newest = api.submit()
                val now = Instant.now()
                listOf(waiting, cancelled, newest).forEachIndexed { order, id ->
                    sql.update(
                        "UPDATE platform.tenant_requests SET created_at = ? WHERE id = ?",
                        Timestamp.from(now.plusSeconds(order.toLong())),
                        id,
                    )
                }

                try {
                    val pending =
                        api
                            .get("/api/requests?status=PENDING")
                            .json()
                            .get("requests")
                            .values()
                            .map { it.get("id").asString() }
                    val all =
                        api
                            .get("/api/requests")
                            .json()
                            .get("requests")
                            .values()
                            .map { it.get("id").asString() }

                    pending.take(2) shouldBe listOf(newest.toString(), waiting.toString())
                    pending shouldNotContain cancelled.toString()
                    all.take(3) shouldBe listOf(newest, cancelled, waiting).map { it.toString() }
                    api
                        .get("/api/requests?status=CANCELLED")
                        .json()
                        .get("requests")
                        .first()
                        .get("id")
                        .asString() shouldBe cancelled.toString()
                } finally {
                    listOf(waiting, newest).forEach { api.post("/api/requests/$it/cancel") }
                }
            }

            test("an unknown status answers 422") {
                api.get("/api/requests?status=WAITING").status shouldBe 422
            }
        }

        context("direct actions") {
            test("an active tenant is suspended and resumed") {
                val tenant = activeTenant()

                api.post("/api/tenants/$tenant/suspend").status shouldBe 204
                statusOf(tenant) shouldBe TenantStatus.SUSPENDED.name

                api.post("/api/tenants/$tenant/resume").status shouldBe 204
                statusOf(tenant) shouldBe TenantStatus.ACTIVE.name
            }

            test("a suspended tenant starts offboarding, waits for the period and is cancelled") {
                val tenant = activeTenant()
                api.post("/api/tenants/$tenant/suspend")

                val started = api.post("/api/tenants/$tenant/offboarding")

                started.status shouldBe 202
                val after = Instant.parse(started.json().get("deletionAfter").asString())
                Duration.between(Instant.now(), after).toDays() shouldBe 29
                api.get("/api/tenants/$tenant").json().run {
                    get("status").asString() shouldBe TenantStatus.OFFBOARDING.name
                    Instant.parse(get("offboardingAfter").asString()) shouldBe after
                }
                environment.events(tenant).last() shouldBe TenancyEvents.OFFBOARDING_STARTED

                api.delete("/api/tenants/$tenant/offboarding").status shouldBe 204
                statusOf(tenant) shouldBe TenantStatus.SUSPENDED.name
                api
                    .get("/api/tenants/$tenant")
                    .json()
                    .get("offboardingAfter")
                    .isNull shouldBe true
            }

            test("an active tenant cannot start offboarding, and one that is not offboarding cannot cancel") {
                val tenant = activeTenant()

                api.post("/api/tenants/$tenant/offboarding").status shouldBe 422
                api.delete("/api/tenants/$tenant/offboarding").status shouldBe 422
                statusOf(tenant) shouldBe TenantStatus.ACTIVE.name
            }

            test("a new tenant shows its plan with nothing on top") {
                tenantJson(activeTenant()).run {
                    get("plan").asString() shouldBe "FREE"
                    get("grants").isEmpty shouldBe true
                    get("overrides").isEmpty shouldBe true
                    get("entitlements").get("features").isEmpty shouldBe true
                    get("entitlements").get("limits").get("MAX_USERS").asLong() shouldBe 100
                }
            }

            test("a stale version answers 409") {
                val tenant = activeTenant()
                sql.update(
                    """
                    CREATE FUNCTION platform.skip_update() RETURNS trigger LANGUAGE plpgsql AS
                    $$ BEGIN RETURN NULL; END $$
                    """,
                )
                sql.update(
                    "CREATE TRIGGER skip_update BEFORE UPDATE ON platform.tenants FOR EACH ROW EXECUTE FUNCTION platform.skip_update()",
                )

                try {
                    api.post("/api/tenants/$tenant/suspend").status shouldBe 409
                } finally {
                    sql.update("DROP FUNCTION platform.skip_update CASCADE")
                }
            }

            test("an unknown id answers 404") {
                val unknown = UUID.randomUUID()

                listOf(
                    api.get("/api/requests/$unknown"),
                    approver.post("/api/requests/$unknown/approve"),
                    approver.post("/api/requests/$unknown/reject", """{"reason":"unknown"}"""),
                    api.post("/api/requests/$unknown/cancel"),
                    api.get("/api/tenants/$unknown"),
                    api.post("/api/tenants/$unknown/suspend"),
                    api.post("/api/tenants/$unknown/resume"),
                    api.post("/api/tenants/$unknown/offboarding"),
                    api.delete("/api/tenants/$unknown/offboarding"),
                ).map { it.status } shouldBe List(9) { 404 }
            }

            test("a malformed id answers 400") {
                api.get("/api/tenants/nonsense").status shouldBe 400
                api.get("/api/requests/nonsense").status shouldBe 400
                approver.post("/api/requests/nonsense/approve").status shouldBe 400
            }
        }

        context("roles") {
            val bus = application.getBean(CommandBus::class.java)
            val queries = application.getBean(QueryBus::class.java)

            test("the CLI role can neither approve nor reject, and each refusal is recorded") {
                val id = api.submit()
                sql.update("DELETE FROM platform.operator_audit")

                shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { bus.dispatch(ApproveRequest(id)) } }
                shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { bus.dispatch(RejectRequest(id, "cli")) } }

                environment.audit().map { it["action"] } shouldBe listOf("access.denied", "access.denied")
                environment.audit().map { it["actor"] } shouldBe listOf("cli", "cli")
                requestStatusOf(id) shouldBe "PENDING"
            }

            test("the CLI role submits, reads, lists and cancels its own requests") {
                val id =
                    SecurityContext.with(cli) {
                        bus.dispatch(SubmitTenantRequest("Acme", null, null, CONTACT, Plan.FREE, emptySet(), emptyMap()))
                    }

                api.get("/api/requests/$id").json().run {
                    get("author").asString() shouldBe "cli"
                    get("authorName").isNull shouldBe true
                }
                SecurityContext.with(cli) {
                    queries.ask(GetRequest(id)).author shouldBe "cli"
                    queries.ask(ListRequests("PENDING")).map { it.id } shouldContain id
                    bus.dispatch(CancelRequest(id))
                }

                requestStatusOf(id) shouldBe "CANCELLED"
            }

            test("a role without the permission is refused and recorded") {
                val tenant = activeTenant()
                sql.update("DELETE FROM platform.operator_audit")

                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(Principal(Actor.Operator("support"), Role("Support"))) {
                        bus.dispatch(RequestEntitlements(tenant, Plan.HUB, emptySet(), emptyMap()))
                    }
                }

                environment.audit().map { it["action"] } shouldBe listOf("access.denied")
            }

            test("a command with a contact or a reason does not print it, nor a request read back") {
                val now = Instant.now()
                val rejected =
                    RequestResponse(
                        UUID.randomUUID(),
                        "CREATE",
                        "REJECTED",
                        OPERATOR_EMAIL,
                        OPERATOR_NAME,
                        tenantId = null,
                        "Acme",
                        customerRef = null,
                        "acme",
                        REQUEST_MASK,
                        from = null,
                        to = null,
                        approvals = emptyList(),
                        requiredApprovals = 2,
                        APPROVER_EMAIL,
                        APPROVER_NAME,
                        now,
                        "secret reason",
                        now,
                        effectiveAt = null,
                        failure = null,
                        vetoedBy = APPROVER_EMAIL,
                        vetoedByName = APPROVER_NAME,
                        vetoedAt = now,
                        vetoReason = "secret veto",
                    )

                SubmitTenantRequest("Acme", null, null, CONTACT, Plan.FREE, emptySet(), emptyMap()).toString() shouldNotContain CONTACT
                RejectRequest(UUID.randomUUID(), "secret reason").toString() shouldNotContain "secret reason"
                VetoRequest(UUID.randomUUID(), "secret veto").toString() shouldNotContain "secret veto"
                rejected.toString() shouldNotContain "secret reason"
                rejected.toString() shouldNotContain "secret veto"
            }
        }

        context("responses") {
            test("every one carries the security headers, a refusal too") {
                val request = api.get("/api/requests/${api.submit()}")
                val refusal = api.get("/api/tenants/${UUID.randomUUID()}")

                listOf(request, refusal).forEach {
                    it.header("Strict-Transport-Security") shouldBe "max-age=31536000; includeSubDomains"
                    it.header("X-Content-Type-Options") shouldBe "nosniff"
                    it.header("Referrer-Policy") shouldBe "no-referrer"
                    it.header("Content-Security-Policy").orEmpty() shouldContain "frame-ancestors 'none'"
                    it.header("Cache-Control") shouldBe "no-store"
                }
            }

            test("TRACE is refused") {
                api.trace("/api/tenants/${UUID.randomUUID()}").status shouldBe 405
            }

            test("a body names its charset") {
                api.get("/api/requests/${api.submit()}").header("Content-Type") shouldBe "application/json;charset=UTF-8"
            }
        }

        context("audit") {
            test("submitting, approving, suspending, resuming, offboarding and cancelling each write a record") {
                val id = api.submit()
                approver.approve(id)
                val tenant = api.tenantOf(id)
                activate(tenant)
                api.post("/api/tenants/$tenant/suspend")
                api.post("/api/tenants/$tenant/resume")
                api.post("/api/tenants/$tenant/suspend")
                api.post("/api/tenants/$tenant/offboarding")
                api.delete("/api/tenants/$tenant/offboarding")

                val records = environment.audit()

                records.map { it["action"] to it["actor"] }.shouldContainExactlyInAnyOrder(
                    "tenant.request_submitted" to api.operator.toString(),
                    "tenant.request_approved" to approver.operator.toString(),
                    "tenant.approved" to approver.operator.toString(),
                    "tenant.suspended" to api.operator.toString(),
                    "tenant.resumed" to api.operator.toString(),
                    "tenant.suspended" to api.operator.toString(),
                    "tenant.offboarding_started" to api.operator.toString(),
                    "tenant.offboarding_cancelled" to api.operator.toString(),
                )
                val (onRequest, onTenant) = records.partition { it["action"].toString().startsWith("tenant.request_") }
                onRequest.forEach { it["details"].toString() shouldContain "\"target\": \"tenant_request:$id\"" }
                onTenant.forEach { it["tenant_id"] shouldBe tenant }
                onTenant.single { it["action"] == "tenant.approved" }["details"].toString() shouldContain "\"request_id\": \"$id\""
                records.forEach { it["details"].toString() shouldContain "\"ip\": \"127.0.0.1\"" }
            }

            test("a rejection and a cancellation each write a record without the reason") {
                val rejected = api.submit()
                val cancelled = api.submit()
                sql.update("DELETE FROM platform.operator_audit")

                approver.post("/api/requests/$rejected/reject", """{"reason":"no contract yet"}""")
                api.post("/api/requests/$cancelled/cancel")

                val records = environment.audit()
                records.map { it["action"] to it["actor"] }.shouldContainExactly(
                    "tenant.request_rejected" to approver.operator.toString(),
                    "tenant.request_cancelled" to api.operator.toString(),
                )
                records.first()["details"].toString() shouldContain "tenant_request:$rejected"
                records.last()["details"].toString() shouldContain "tenant_request:$cancelled"
                records.toString() shouldNotContain "no contract yet"
            }

            test("a refused action leaves no record of a change") {
                val id = api.submit()
                sql.update("DELETE FROM platform.operator_audit")

                api.post("/api/requests/$id/approve")

                environment.audit().shouldBeEmpty()
            }

            test("reading writes no record") {
                val id = api.submit()
                sql.update("DELETE FROM platform.operator_audit")

                api.get("/api/requests/$id")
                api.get("/api/requests")

                environment.audit().shouldBeEmpty()
            }

            test("the audit keeps no contact") {
                api.submit()

                environment.audit().toString() shouldNotContain CONTACT
            }
        }

        context("principal") {
            test("a request without a session is refused and recorded, in the local profile too") {
                val other = OpsEnvironment()
                runApplication<OpsApplication>(*other.arguments, "--spring.profiles.active=local").use { context ->
                    val anonymous = OpsClient(context.environment.getProperty("local.server.port"))
                    val unknown = UUID.randomUUID()

                    val answers =
                        listOf(
                            anonymous.post("/api/requests/tenants", """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE"}"""),
                            anonymous.post("/api/tenants/$unknown/requests/entitlements", """{"plan":"HUB"}"""),
                            anonymous.post("/api/tenants/$unknown/requests/admin-reinvite", """{"contact":"$CONTACT"}"""),
                            anonymous.get("/api/requests"),
                            anonymous.get("/api/requests/$unknown"),
                            anonymous.post("/api/requests/$unknown/approve"),
                            anonymous.post("/api/requests/$unknown/reject", """{"reason":"no"}"""),
                            anonymous.post("/api/requests/$unknown/cancel"),
                            anonymous.post("/api/tenants/$unknown/suspend"),
                            anonymous.post("/api/tenants/$unknown/resume"),
                            anonymous.get("/api/tenants/$unknown"),
                        )

                    answers.map { it.status } shouldBe List(11) { 401 }
                    other.audit().map { it["actor"] } shouldBe List(11) { "anonymous" }
                    other.sql.queryForObject("SELECT count(*) FROM platform.tenant_requests", Int::class.java) shouldBe 0
                }
            }

            listOf("prod", "staging").forEach { profile ->
                test("the $profile profile refuses to start beside the local one") {
                    val failure =
                        shouldThrow<Exception> {
                            runApplication<OpsApplication>(*environment.tlsArguments, "--spring.profiles.active=local,$profile")
                        }

                    generateSequence(failure as Throwable) { it.cause }.last().message.orEmpty() shouldContain
                        "refused beside the $profile one"
                }
            }
        }
    })
