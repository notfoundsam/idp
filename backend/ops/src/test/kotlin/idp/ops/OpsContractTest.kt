package idp.ops

import idp.audience.operator.application.command.CatalogChangeKind
import idp.audience.operator.application.command.OperatorChangeKind
import idp.audience.operator.web.ProductAttribute
import idp.audience.operator.web.ProductSignatureAlgorithm
import idp.audience.operator.web.ProductSignedPart
import idp.catalog.application.ReleasedAttribute
import idp.catalog.application.SignatureAlgorithm
import idp.catalog.application.SignedPart
import idp.sharedkernel.scheduling.ScheduledOutcome
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantStatus
import idp.sharedkernel.testing.OpenApiContract
import idp.sharedkernel.testing.asMap
import idp.sharedkernel.testing.mappedOperations
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import org.springframework.boot.runApplication
import tools.jackson.databind.JsonNode
import java.io.File
import java.time.Duration
import java.util.UUID

class OpsContractTest :
    FunSpec({
        val contract = OpenApiContract(File("../../contracts/openapi/ops.yaml"))
        val environment = OpsEnvironment()
        val application = environment.start()
        val port = application.environment.getProperty("local.server.port")
        val api = environment.signedIn(port, OPERATOR_EMAIL, OPERATOR_NAME)

        afterSpec { application.close() }

        /** A refusal may come without the body its status can carry, as most broken rules do. */
        fun OpsResponse.conforms(
            method: String,
            template: String,
        ): OpsResponse {
            contract.statuses(method, template) shouldContain status
            if (status < 300 || body.isNotEmpty()) {
                contract.responseSchema(method, template, status)?.let { contract.shouldMatch(json(), it) }
            }
            return this
        }

        val approver = environment.signedIn(port, APPROVER_EMAIL, APPROVER_NAME)
        val bystander = environment.signedIn(port, approver = false)
        val requestTenant = "/api/requests/tenants"
        val request = "/api/requests/{id}"

        fun body(without: String? = null): String =
            mapOf("companyName" to "Acme", "contact" to CONTACT, "plan" to "FREE")
                .filterKeys { it != without }
                .entries
                .joinToString(",", "{", "}") { (name, value) -> "\"$name\":\"$value\"" }

        fun created(): String =
            api
                .post(requestTenant, body())
                .conforms("POST", requestTenant)
                .also { it.status shouldBe 201 }
                .json()
                .get("id")
                .asString()

        fun activate(tenant: UUID) {
            environment.sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
        }

        test("the controllers and the contract list the same operations") {
            mappedOperations(application) shouldBe contract.operations
        }

        test("the request bodies name what the controllers read") {
            contract.requestSchema("POST", requestTenant)["properties"].asMap().keys shouldBe
                setOf("companyName", "customerRef", "subdomain", "contact", "plan", "grants", "overrides", "products")
            contract.requestSchema("POST", "/api/tenants/{id}/requests/entitlements")["properties"].asMap().keys shouldBe
                setOf("plan", "grants", "overrides", "products")
            contract.requestSchema("POST", "/api/tenants/{id}/requests/admin-reinvite")["properties"].asMap().keys shouldBe
                setOf("contact")
            contract.requestSchema("POST", "$request/reject")["properties"].asMap().keys shouldBe setOf("reason")
            contract.requestSchema("POST", "$request/veto")["properties"].asMap().keys shouldBe setOf("reason")
            contract.queryParameters("GET", "/api/requests") shouldBe setOf("status", "limit", "before", "beforeId")
            contract.queryParameters("GET", "/api/tenants") shouldBe setOf("search", "status", "plan", "limit", "before", "beforeId")
            contract.requestSchema("POST", "/api/session")["properties"].asMap().keys shouldBe
                setOf("credentialId", "userHandle", "authenticatorData", "clientDataJson", "signature")
            contract.requestSchema("POST", "/api/enrolment/options")["properties"].asMap().keys shouldBe setOf("token")
            contract.requestSchema("POST", "/api/enrolment")["properties"].asMap().keys shouldBe
                setOf("token", "attestationObject", "clientDataJson", "label")
        }

        test("the bodies of the passkeys and the operator changes name what the controllers read") {
            contract.requestSchema("POST", "/api/me/passkeys")["properties"].asMap().keys shouldBe
                setOf("attestationObject", "clientDataJson", "label")
            contract.requestSchema("POST", "/api/operator-changes")["properties"].asMap().keys shouldBe
                setOf("kind", "displayName", "email", "operatorId")
            contract.requestSchema("POST", "/api/operator-changes/{id}/reject")["properties"].asMap().keys shouldBe setOf("reason")
            contract.requestSchema("POST", "/api/operator-changes/{id}/veto")["properties"].asMap().keys shouldBe setOf("reason")
            contract.queryParameters("GET", "/api/operator-changes") shouldBe setOf("status")
            contract.schema("OperatorChangeKind")["enum"] shouldBe OperatorChangeKind.entries.map { it.name }
            contract.schema("OperatorStatus")["enum"] shouldBe listOf("INVITED", "ACTIVE", "REMOVED")
            contract.schema("OperatorChangeStatus")["enum"] shouldBe
                listOf("PENDING", "SCHEDULED", "APPROVED", "REJECTED", "CANCELLED", "VETOED", "FAILED")
        }

        test("listing, adding and removing own passkeys conform, a stale login too") {
            val passkeys = "/api/me/passkeys"
            val options = "$passkeys/options"
            val one = "$passkeys/{id}"
            val client = environment.signedIn(port)

            client.get(passkeys).conforms("GET", passkeys).status shouldBe 200
            OpsClient(port).get(passkeys).conforms("GET", passkeys).status shouldBe 401
            val offered = client.post(options).conforms("POST", options)
            offered.status shouldBe 200
            val body = OperatorPasskey().addition(offered.json(), "Backup")
            val added = client.post(passkeys, body).conforms("POST", passkeys)
            added.status shouldBe 201
            client.post(passkeys, body).conforms("POST", passkeys).status shouldBe 422
            client.post(passkeys, """{"attestationObject":"!","clientDataJson":"!"}""").conforms("POST", passkeys).status shouldBe 400
            val id = added.json().get("id").asString()
            client.delete("$passkeys/${UUID.randomUUID()}").conforms("DELETE", one).status shouldBe 404
            client.delete("$passkeys/nonsense").conforms("DELETE", one).status shouldBe 400
            client.delete("$passkeys/$id").conforms("DELETE", one).status shouldBe 204
            val last =
                client
                    .get(passkeys)
                    .json()
                    .get("passkeys")
                    .single()
                    .get("id")
                    .asString()
            client.delete("$passkeys/$last").conforms("DELETE", one).status shouldBe 422

            environment.clock.offset += Duration.ofMinutes(11)
            client.post(options).conforms("POST", options).status shouldBe 403
            client.post(passkeys, body).conforms("POST", passkeys).status shouldBe 403
            environment.reenrol(client.operator)
            client.post(options).conforms("POST", options).status shouldBe 401
        }

        test("the operators and the whole path of an operator change conform") {
            val changes = "/api/operator-changes"
            val change = "$changes/{id}"
            val other = environment.signedIn(port)
            val email = "${UUID.randomUUID()}@platform.example"
            val add = """{"kind":"ADD","displayName":"Contract $email","email":"$email"}"""

            fun idOf(response: OpsResponse): String {
                response.status shouldBe 201
                return response.json().get("id").asString()
            }

            api.get("/api/operators").conforms("GET", "/api/operators").status shouldBe 200
            val id = idOf(api.post(changes, add).conforms("POST", changes))
            api.post(changes, add).conforms("POST", changes).status shouldBe 409
            api.post(changes, """{"kind":"ADD"}""").conforms("POST", changes).status shouldBe 422
            api.post(changes, """{"kind":"GRANT_APPROVER"}""").conforms("POST", changes).status shouldBe 422
            api
                .post(changes, """{"kind":"REVOKE_APPROVER","operatorId":"${bystander.operator}"}""")
                .conforms("POST", changes)
                .status shouldBe 422
            api
                .post(changes, """{"kind":"ADD","displayName":"Outsider","email":"outsider@other.example"}""")
                .conforms("POST", changes)
                .run {
                    status shouldBe 422
                    json().get("error").asString() shouldBe "operator_email_domain"
                }
            api.post(changes, """{"kind":"REMOVE","operatorId":"${UUID.randomUUID()}"}""").conforms("POST", changes).status shouldBe 404
            api.post(changes, """{"kind":"PROMOTE"}""").conforms("POST", changes).status shouldBe 400
            api.get("$changes/$id").conforms("GET", change).status shouldBe 200
            api.get("$changes/${UUID.randomUUID()}").conforms("GET", change).status shouldBe 404
            api.get("$changes/nonsense").conforms("GET", change).status shouldBe 400
            api.get(changes).conforms("GET", changes).status shouldBe 200
            api.get("$changes?status=WAITING").conforms("GET", changes).status shouldBe 422
            contract.schema("RequestStatus")["enum"].let { it as List<*> }.forEach {
                api.get("$changes?status=$it").conforms("GET", changes).status shouldBe 200
            }
            api.post("$changes/$id/approve").conforms("POST", "$change/approve").status shouldBe 422
            bystander.post("$changes/$id/approve").conforms("POST", "$change/approve").run {
                status shouldBe 403
                json().get("error").asString() shouldBe "approver_required"
            }
            other.post("$changes/${UUID.randomUUID()}/approve").conforms("POST", "$change/approve").status shouldBe 404
            other.post("$changes/$id/approve").conforms("POST", "$change/approve").status shouldBe 204
            other.post("$changes/$id/approve").conforms("POST", "$change/approve").status shouldBe 422
            api.get("$changes/$id").conforms("GET", change).status shouldBe 200
            val veto = "$change/veto"
            bystander.post("$changes/$id/veto", "{}").conforms("POST", veto).status shouldBe 400
            bystander.post("$changes/$id/veto", """{"reason":" "}""").conforms("POST", veto).status shouldBe 422
            bystander.post("$changes/$id/veto", """{"reason":"not yet"}""").conforms("POST", veto).status shouldBe 204
            bystander.post("$changes/$id/veto", """{"reason":"not yet"}""").conforms("POST", veto).status shouldBe 409
            bystander.post("$changes/${UUID.randomUUID()}/veto", """{"reason":"no"}""").conforms("POST", veto).status shouldBe 404
            bystander.post("$changes/nonsense/veto", """{"reason":"no"}""").conforms("POST", veto).status shouldBe 400
            api
                .get("$changes/$id")
                .conforms("GET", change)
                .json()
                .get("status")
                .asString() shouldBe "VETOED"
            api.get("$changes?status=VETOED").conforms("GET", changes).status shouldBe 200

            val target = environment.signedIn(port)
            val removal = idOf(api.post(changes, """{"kind":"REMOVE","operatorId":"${target.operator}"}""").conforms("POST", changes))
            val reenrol = idOf(other.post(changes, """{"kind":"REENROL","operatorId":"${api.operator}"}""").conforms("POST", changes))
            target.post("$changes/$removal/veto", """{"reason":"keep me"}""").conforms("POST", "$change/veto").status shouldBe 422
            other.post("$changes/$removal/reject", "{}").conforms("POST", "$change/reject").status shouldBe 400
            other.post("$changes/$removal/reject", """{"reason":" "}""").conforms("POST", "$change/reject").status shouldBe 422
            other.post("$changes/$removal/reject", """{"reason":"no"}""").conforms("POST", "$change/reject").status shouldBe 204
            api.get("$changes/$removal").conforms("GET", change).status shouldBe 200
            other.post("$changes/$reenrol/cancel").conforms("POST", "$change/cancel").status shouldBe 204
            other.post("$changes/$reenrol/cancel").conforms("POST", "$change/cancel").status shouldBe 422
            other.post("$changes/${UUID.randomUUID()}/cancel").conforms("POST", "$change/cancel").status shouldBe 404
        }

        test("the bodies and names of the catalog are those of the code") {
            val settings = contract.schema("ProductSettings")["properties"].asMap()
            contract.requestSchema("POST", "/api/catalog-changes")["properties"].asMap().keys shouldBe
                setOf("kind", "productId", "entityId", "settings", "publicKey", "resume")
            contract.queryParameters("GET", "/api/catalog-changes") shouldBe setOf("status")
            contract.schema("CatalogChangeKind")["enum"] shouldBe CatalogChangeKind.entries.map { it.name }
            settings["attributes"].asMap()["items"].asMap()["enum"] shouldBe ReleasedAttribute.entries.map { it.name }
            settings["signedPart"].asMap()["enum"] shouldBe SignedPart.entries.map { it.name }
            settings["signatureAlgorithm"].asMap()["enum"] shouldBe SignatureAlgorithm.entries.map { it.name }
            ProductAttribute.entries.map { it.name } shouldBe ReleasedAttribute.entries.map { it.name }
            ProductSignedPart.entries.map { it.name } shouldBe SignedPart.entries.map { it.name }
            ProductSignatureAlgorithm.entries.map { it.name } shouldBe SignatureAlgorithm.entries.map { it.name }
        }

        test("the products and the whole path of a catalog change conform") {
            val changes = "/api/catalog-changes"
            val change = "$changes/{id}"
            val product = "/api/products/{id}"
            val unknown = UUID.randomUUID()

            fun submit(
                body: String,
                status: Int = 201,
            ): OpsResponse = api.post(changes, body).conforms("POST", changes).also { it.status shouldBe status }

            fun OpsResponse.id() = json().get("id").asString()

            fun carryOut(id: String) {
                approver.post("$changes/$id/approve").conforms("POST", "$change/approve").status shouldBe 204
                environment.applyDueCatalogChange(UUID.fromString(id)) shouldBe ScheduledOutcome.APPLIED
            }

            api.get("/api/products").conforms("GET", "/api/products").status shouldBe 200
            val register = catalogRegistration("Contract")
            val id = submit(register).id()
            submit(register, 409)
            submit("""{"kind":"REGISTER"}""", 422)
            submit("""{"kind":"REPLACE"}""", 400)
            submit("""{"kind":"ADD_KEY","productId":"$unknown","publicKey":"x"}""", 404)
            api.get("$changes/$id").conforms("GET", change).status shouldBe 200
            api.get("$changes/$unknown").conforms("GET", change).status shouldBe 404
            api.get("$changes/nonsense").conforms("GET", change).status shouldBe 400
            api.get(changes).conforms("GET", changes).status shouldBe 200
            api.get("$changes?status=PENDING").conforms("GET", changes).status shouldBe 200
            api.get("$changes?status=WAITING").conforms("GET", changes).status shouldBe 422
            api.post("$changes/$id/approve").conforms("POST", "$change/approve").status shouldBe 422
            bystander.post("$changes/$id/approve").conforms("POST", "$change/approve").status shouldBe 403
            approver.post("$changes/$unknown/approve").conforms("POST", "$change/approve").status shouldBe 404
            carryOut(id)
            api.get("$changes/$id").conforms("GET", change).status shouldBe 200

            val registered =
                api
                    .get("/api/products")
                    .conforms("GET", "/api/products")
                    .json()
                    .get("products")
                    .single { it.get("settings").get("name").asString() == "Contract" }
            val productId = registered.get("id").asString()
            val kid =
                registered
                    .get("keys")
                    .single()
                    .get("kid")
                    .asString()
            api.get("/api/products/$productId").conforms("GET", product).status shouldBe 200
            api.get("/api/products/$unknown").conforms("GET", product).status shouldBe 404
            api.get("/api/products/nonsense").conforms("GET", product).status shouldBe 400

            val update = submit("""{"kind":"UPDATE","productId":"$productId","settings":${catalogSettings("Moved")}}""").id()
            submit("""{"kind":"UPDATE","productId":"$productId","settings":${catalogSettings("Again")}}""", 409)
            approver.post("$changes/$update/approve").status shouldBe 204
            val veto = "$change/veto"
            bystander.post("$changes/$update/veto", "{}").conforms("POST", veto).status shouldBe 400
            bystander.post("$changes/$update/veto", """{"reason":" "}""").conforms("POST", veto).status shouldBe 422
            bystander.post("$changes/$update/veto", """{"reason":"no"}""").conforms("POST", veto).status shouldBe 204
            bystander.post("$changes/$update/veto", """{"reason":"no"}""").conforms("POST", veto).status shouldBe 409
            bystander.post("$changes/$unknown/veto", """{"reason":"no"}""").conforms("POST", veto).status shouldBe 404

            val added = """{"kind":"ADD_KEY","productId":"$productId","publicKey":"${catalogKey()}"}"""
            val rejected = submit(added).id()
            approver.post("$changes/$rejected/reject", "{}").conforms("POST", "$change/reject").status shouldBe 400
            approver.post("$changes/$rejected/reject", """{"reason":"no"}""").conforms("POST", "$change/reject").status shouldBe 204
            approver.post("$changes/$rejected/reject", """{"reason":"no"}""").conforms("POST", "$change/reject").status shouldBe 422
            val cancelled = submit(added).id()
            approver.post("$changes/$cancelled/cancel").conforms("POST", "$change/cancel").status shouldBe 422
            api.post("$changes/$cancelled/cancel").conforms("POST", "$change/cancel").status shouldBe 204
            api.post("$changes/$unknown/cancel").conforms("POST", "$change/cancel").status shouldBe 404

            val key = "$product/keys/{kid}"
            bystander.delete("/api/products/$productId/keys/$kid").conforms("DELETE", key).status shouldBe 204
            bystander.delete("/api/products/$productId/keys/$kid").conforms("DELETE", key).status shouldBe 404
            bystander.post("/api/products/$productId/suspend").conforms("POST", "$product/suspend").status shouldBe 204
            bystander.post("/api/products/$unknown/suspend").conforms("POST", "$product/suspend").status shouldBe 404
            api.get("/api/products/$productId").conforms("GET", product).status shouldBe 200
        }

        test("an enrolment, a login, a step-up and a logout conform") {
            val session = "/api/session"
            val options = "/api/session/options"
            val enrolment = "/api/enrolment"
            val operator = environment.invite("contract@platform.example")
            val browser = OpsClient(port)

            browser.get(session).conforms("GET", session).status shouldBe 401
            browser.post("$enrolment/options", """{"token":"unknown"}""").conforms("POST", "$enrolment/options").status shouldBe 422
            browser.post("$enrolment/options", "{}").conforms("POST", "$enrolment/options").status shouldBe 400
            val offered = browser.post("$enrolment/options", """{"token":"${operator.token}"}""").conforms("POST", "$enrolment/options")
            offered.status shouldBe 200
            browser.post(enrolment, """{"token":"${operator.token}"}""").conforms("POST", enrolment).status shouldBe 400
            val attestation = browser.passkey.attestation(operator.token, offered.json())
            browser.post(enrolment, attestation).conforms("POST", enrolment).status shouldBe 204
            browser.post(enrolment, attestation).conforms("POST", enrolment).status shouldBe 422

            val challenge = browser.post(options).conforms("POST", options).json()
            val assertion = browser.passkey.assertion(challenge)
            browser.post(session, """{"credentialId":"!"}""").conforms("POST", session).status shouldBe 400
            browser.post(session, assertion).conforms("POST", session).status shouldBe 200
            browser.post(session, assertion).conforms("POST", session).status shouldBe 422
            browser.get(session).conforms("GET", session).status shouldBe 200
            browser.post(session, browser.passkey.assertion(browser.post(options).json())).conforms("POST", session).status shouldBe 200
            browser.cookies.remove(CSRF_COOKIE)
            browser.post(options).conforms("POST", options).status shouldBe 403
            browser.cookies.remove(CSRF_COOKIE)
            browser.delete(session).conforms("DELETE", session).status shouldBe 403
            browser.get(session)
            browser.delete(session).conforms("DELETE", session).status shouldBe 204
            browser.delete(session).conforms("DELETE", session).status shouldBe 204
        }

        test("a session whose operator was invited again ends as the contract says") {
            val environmentPath = "/api/environment"
            val ended = environment.signedIn(port)
            val again = environment.signedIn(port)
            val third = environment.signedIn(port)
            val token = environment.invite("late@platform.example").token

            ended
                .get(environmentPath)
                .conforms("GET", environmentPath)
                .json()
                .get("label")
                .asString() shouldBe "test"
            OpsClient(port).get(environmentPath).conforms("GET", environmentPath).status shouldBe 200
            listOf(ended, again, third).forEach { environment.reenrol(it.operator) }

            ended.get(environmentPath).conforms("GET", environmentPath).status shouldBe 401
            again.post("/api/session/options").conforms("POST", "/api/session/options").status shouldBe 200
            third.delete("/api/session").conforms("DELETE", "/api/session").status shouldBe 204
            environment.signedIn(port).also { environment.reenrol(it.operator) }.run {
                post("/api/enrolment/options", """{"token":"$token"}""").conforms("POST", "/api/enrolment/options").status shouldBe 200
            }
        }

        test("a required field cannot be left out") {
            (contract.requestSchema("POST", requestTenant)["required"] as List<*>).forEach { field ->
                api.post(requestTenant, body(without = field as String)).conforms("POST", requestTenant).status shouldBe 400
            }
        }

        test("the request statuses of the contract are those of the code") {
            contract.schema("RequestStatus")["enum"] shouldBe
                listOf("PENDING", "SCHEDULED", "APPROVED", "REJECTED", "CANCELLED", "VETOED", "FAILED")
            api.get("/api/requests?status=WAITING").conforms("GET", "/api/requests").status shouldBe 422
            contract.schema("RequestStatus")["enum"].let { it as List<*> }.forEach {
                api.get("/api/requests?status=$it").conforms("GET", "/api/requests").status shouldBe 200
            }
        }

        test("the lists of tenants and requests go on from their cursor and refuse a broken one") {
            repeat(3) { approver.post("/api/requests/${created()}/approve").status shouldBe 204 }
            listOf("tenants", "requests").forEach { list ->
                val path = "/api/$list"

                fun ids(page: JsonNode) = page.get(list).values().map { it.get("id").asString() }
                val query = if (list == "tenants") "limit=2" else "limit=2&status=APPROVED"
                val first = api.get("$path?$query").conforms("GET", path).json()
                ids(first) shouldHaveSize 2
                val next = first.get("next").let { "before=${it.get("before").asString()}&beforeId=${it.get("beforeId").asString()}" }
                val second = api.get("$path?$query&$next").conforms("GET", path).json()
                ids(second).shouldNotBeEmpty()
                ids(second).intersect(ids(first).toSet()).shouldBeEmpty()

                listOf("limit=0", "limit=101", "limit=x", "before=2026-12-01T00:00:00Z", "beforeId=${UUID.randomUUID()}", "before=x")
                    .forEach { api.get("$path?$it").conforms("GET", path).status shouldBe 400 }
                OpsClient(port).get(path).conforms("GET", path).status shouldBe 401
            }
        }

        test("the filters of the tenants conform") {
            val tenants = "/api/tenants"
            contract.schema("TenantStatus")["enum"] shouldBe TenantStatus.entries.map { it.name }
            val tenant =
                created().let { id ->
                    approver.post("/api/requests/$id/approve")
                    api.tenantOf(UUID.fromString(id))
                }
            val address =
                api
                    .get("$tenants/$tenant")
                    .json()
                    .get("address")
                    .asString()

            fun found(query: String): List<String> =
                api
                    .get("$tenants?$query")
                    .conforms("GET", tenants)
                    .also { it.status shouldBe 200 }
                    .json()
                    .get("tenants")
                    .values()
                    .map { it.get("id").asString() }

            found("search=$address") shouldBe listOf("$tenant")
            found("search=$address&status=ACTIVE&status=APPROVED&plan=FREE") shouldBe listOf("$tenant")
            found("search=$address&status=ACTIVE").shouldBeEmpty()
            found("search=$address&plan=HUB").shouldBeEmpty()
            api.get("$tenants?status=GONE").conforms("GET", tenants).status shouldBe 400
            api.get("$tenants?plan=GOLD").conforms("GET", tenants).status shouldBe 400
            api.get("$tenants?search=${"a".repeat(201)}").conforms("GET", tenants).status shouldBe 422
        }

        test("the whole path of a tenant request conforms") {
            val id = created()

            api.get("/api/requests/$id").conforms("GET", request).status shouldBe 200
            api.get("/api/requests").conforms("GET", "/api/requests").status shouldBe 200
            api.post("/api/requests/$id/approve").conforms("POST", "$request/approve").status shouldBe 422
            bystander.post("/api/requests/$id/approve").conforms("POST", "$request/approve").run {
                status shouldBe 403
                json().get("error").asString() shouldBe "approver_required"
            }
            api.post("/api/requests/$id/reject", """{"reason":"own"}""").conforms("POST", "$request/reject").status shouldBe 422
            approver.post("/api/requests/$id/approve").conforms("POST", "$request/approve").status shouldBe 204
            approver.post("/api/requests/$id/approve").conforms("POST", "$request/approve").status shouldBe 422
            api.get("/api/requests/$id").conforms("GET", request).status shouldBe 200
            val tenant = api.tenantOf(UUID.fromString(id))

            api.get("/api/tenants/$tenant").conforms("GET", "/api/tenants/{id}").status shouldBe 200
            api.post("/api/tenants/$tenant/suspend").conforms("POST", "/api/tenants/{id}/suspend").status shouldBe 422
            api.post("/api/tenants/$tenant/resume").conforms("POST", "/api/tenants/{id}/resume").status shouldBe 422
            activate(tenant)
            api.post("/api/tenants/$tenant/suspend").conforms("POST", "/api/tenants/{id}/suspend").status shouldBe 204
            api.post("/api/tenants/$tenant/resume").conforms("POST", "/api/tenants/{id}/resume").status shouldBe 204
        }

        test("a rejection and a cancellation conform") {
            val rejected = created()
            val cancelled = created()

            approver.post("/api/requests/$rejected/reject", "{}").conforms("POST", "$request/reject").status shouldBe 400
            approver.post("/api/requests/$rejected/reject", """{"reason":" "}""").conforms("POST", "$request/reject").status shouldBe 422
            approver.post("/api/requests/$rejected/reject", """{"reason":"no"}""").conforms("POST", "$request/reject").status shouldBe 204
            approver.post("/api/requests/$cancelled/cancel").conforms("POST", "$request/cancel").status shouldBe 422
            api.post("/api/requests/$cancelled/cancel").conforms("POST", "$request/cancel").status shouldBe 204
            api.post("/api/requests/$cancelled/cancel").conforms("POST", "$request/cancel").status shouldBe 422
            api.get("/api/requests/$rejected").conforms("GET", request).status shouldBe 200
        }

        test("an entitlement request conforms") {
            val path = "/api/tenants/{id}/requests/entitlements"
            val tenant = api.createTenant(approver)

            api.post("/api/tenants/$tenant/requests/entitlements", """{"plan":"HUB"}""").conforms("POST", path).status shouldBe 422
            activate(tenant)
            val id =
                api
                    .post("/api/tenants/$tenant/requests/entitlements", """{"plan":"HUB","grants":[],"overrides":{"MAX_USERS":5}}""")
                    .conforms("POST", path)
                    .also { it.status shouldBe 201 }
                    .json()
                    .get("id")
                    .asString()
            api.post("/api/tenants/$tenant/requests/entitlements", """{"plan":"HUB"}""").conforms("POST", path).status shouldBe 409
            api.get("/api/requests/$id").conforms("GET", request).status shouldBe 200
            environment.sql.update("UPDATE platform.tenants SET plan = 'HUB', version = version + 1 WHERE id = ?", tenant)
            approver.post("/api/requests/$id/approve").conforms("POST", "$request/approve").status shouldBe 409
            api.post("/api/tenants/$tenant/requests/entitlements", """{"plan":"GOLD"}""").conforms("POST", path).status shouldBe 400
            api
                .post("/api/tenants/${UUID.randomUUID()}/requests/entitlements", """{"plan":"HUB"}""")
                .conforms("POST", path)
                .status shouldBe 404
        }

        test("a re-invite request conforms") {
            val path = "/api/tenants/{id}/requests/admin-reinvite"
            val tenant = api.createTenant(approver)
            val body = """{"contact":"$CONTACT"}"""

            api.post("/api/tenants/$tenant/requests/admin-reinvite", body).conforms("POST", path).status shouldBe 422
            activate(tenant)
            val id =
                api
                    .post("/api/tenants/$tenant/requests/admin-reinvite", body)
                    .conforms("POST", path)
                    .also { it.status shouldBe 201 }
                    .json()
                    .get("id")
                    .asString()
            api.get("/api/requests/$id").conforms("GET", request).status shouldBe 200
            approver.post("/api/requests/$id/approve").conforms("POST", "$request/approve").status shouldBe 204
            api
                .get("/api/requests/$id")
                .conforms("GET", request)
                .json()
                .get("status")
                .asString() shouldBe "SCHEDULED"
            val veto = "$request/veto"
            bystander.post("/api/requests/$id/veto", "{}").conforms("POST", veto).status shouldBe 400
            bystander.post("/api/requests/$id/veto", """{"reason":" "}""").conforms("POST", veto).status shouldBe 422
            bystander.post("/api/requests/$id/veto", """{"reason":"not the admin"}""").conforms("POST", veto).status shouldBe 204
            bystander.post("/api/requests/$id/veto", """{"reason":"not the admin"}""").conforms("POST", veto).status shouldBe 409
            bystander.post("/api/requests/${UUID.randomUUID()}/veto", """{"reason":"no"}""").conforms("POST", veto).status shouldBe 404
            bystander.post("/api/requests/nonsense/veto", """{"reason":"no"}""").conforms("POST", veto).status shouldBe 400
            api
                .get("/api/requests/$id")
                .conforms("GET", request)
                .json()
                .get("status")
                .asString() shouldBe "VETOED"
            val applied =
                api
                    .post("/api/tenants/$tenant/requests/admin-reinvite", body)
                    .json()
                    .get("id")
                    .asString()
            val failed =
                api
                    .post("/api/tenants/$tenant/requests/admin-reinvite", body)
                    .json()
                    .get("id")
                    .asString()
            listOf(applied, failed).forEach { approver.post("/api/requests/$it/approve").status shouldBe 204 }
            environment.applyDueRequest(UUID.fromString(applied))
            environment.sql.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)
            environment.applyDueRequest(UUID.fromString(failed))
            api
                .get("/api/requests/$applied")
                .conforms("GET", request)
                .json()
                .get("status")
                .asString() shouldBe "APPROVED"
            api
                .get("/api/requests/$failed")
                .conforms("GET", request)
                .json()
                .get("status")
                .asString() shouldBe "FAILED"
            api.get("/api/requests?status=FAILED").conforms("GET", "/api/requests").status shouldBe 200
            activate(tenant)
            api.post("/api/tenants/$tenant/requests/admin-reinvite", "{}").conforms("POST", path).status shouldBe 400
            api
                .post("/api/tenants/$tenant/requests/admin-reinvite", """{"contact":"nonsense"}""")
                .conforms("POST", path)
                .status shouldBe 422
            api.post("/api/tenants/${UUID.randomUUID()}/requests/admin-reinvite", body).conforms("POST", path).status shouldBe 404
        }

        test("offboarding and its cancellation conform") {
            val offboarding = "/api/tenants/{id}/offboarding"
            val tenant = api.createTenant(approver)

            api.post("/api/tenants/$tenant/offboarding").conforms("POST", offboarding).status shouldBe 422
            environment.sql.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)
            api.post("/api/tenants/$tenant/offboarding").conforms("POST", offboarding).status shouldBe 202
            api.get("/api/tenants/$tenant").conforms("GET", "/api/tenants/{id}").status shouldBe 200
            api.delete("/api/tenants/$tenant/offboarding").conforms("DELETE", offboarding).status shouldBe 204
            api.delete("/api/tenants/$tenant/offboarding").conforms("DELETE", offboarding).status shouldBe 422
            api.delete("/api/tenants/${UUID.randomUUID()}/offboarding").conforms("DELETE", offboarding).status shouldBe 404
        }

        test("the plans, features and limits of the contract are those of the code") {
            contract.schema("Plan")["enum"] shouldBe Plan.entries.map { it.name }
            contract.schema("Feature")["enum"] shouldBe Feature.entries.map { it.name }
            contract.schema("Limit")["enum"] shouldBe Limit.entries.map { it.name }
            contract.schema("Limits")["properties"].asMap().keys shouldBe Limit.entries.map { it.name }.toSet()
        }

        test("every failure a client can cause is in the contract") {
            val unknown = UUID.randomUUID()

            api.get("/api/requests/$unknown").conforms("GET", request).status shouldBe 404
            api.get("/api/requests/nonsense").conforms("GET", request).status shouldBe 400
            approver.post("/api/requests/$unknown/approve").conforms("POST", "$request/approve").status shouldBe 404
            approver.post("/api/requests/nonsense/approve").conforms("POST", "$request/approve").status shouldBe 400
            approver.post("/api/requests/$unknown/reject", """{"reason":"no"}""").conforms("POST", "$request/reject").status shouldBe 404
            api.post("/api/requests/$unknown/cancel").conforms("POST", "$request/cancel").status shouldBe 404
            api.get("/api/tenants/$unknown").conforms("GET", "/api/tenants/{id}").status shouldBe 404
            api.get("/api/tenants/nonsense").conforms("GET", "/api/tenants/{id}").status shouldBe 400
            api.post("/api/tenants/$unknown/suspend").conforms("POST", "/api/tenants/{id}/suspend").status shouldBe 404
            api.post("/api/tenants/$unknown/resume").conforms("POST", "/api/tenants/{id}/resume").status shouldBe 404
            api
                .post(requestTenant, """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE","subdomain":"chosen"}""")
                .conforms("POST", requestTenant)
                .status shouldBe 422
            api
                .post(requestTenant, """{"companyName":"Acme","contact":"$CONTACT","plan":"HUB","subdomain":"INVALID!"}""")
                .conforms("POST", requestTenant)
                .status shouldBe 422
            api
                .post(
                    requestTenant,
                    """{"companyName":"Acme","contact":"$CONTACT","plan":"GOLD"}""",
                ).conforms("POST", requestTenant)
                .status shouldBe
                400
        }

        test("a change without the CSRF token answers as the contract says") {
            val forged = environment.signedIn(port)
            forged.get("/api/tenants/${UUID.randomUUID()}")
            forged.cookies.remove(CSRF_COOKIE)

            forged.post("/api/tenants/${UUID.randomUUID()}/suspend").conforms("POST", "/api/tenants/{id}/suspend").status shouldBe 403
            forged.cookies.remove(CSRF_COOKIE)
            forged.post(requestTenant, body()).conforms("POST", requestTenant).status shouldBe 403
            forged.cookies.remove(CSRF_COOKIE)
            forged.post("/api/requests/${UUID.randomUUID()}/approve").conforms("POST", "$request/approve").status shouldBe 403
            forged.cookies.remove(CSRF_COOKIE)
            forged
                .delete("/api/tenants/${UUID.randomUUID()}/offboarding")
                .conforms("DELETE", "/api/tenants/{id}/offboarding")
                .status shouldBe 403
        }

        test("a request without a principal answers as the contract says") {
            val other = OpsEnvironment()
            runApplication<OpsApplication>(*other.arguments).use { context ->
                val anonymous = OpsClient(context.environment.getProperty("local.server.port"))

                anonymous.get("/api/tenants/${UUID.randomUUID()}").conforms("GET", "/api/tenants/{id}").status shouldBe 401
            }
        }
    })
