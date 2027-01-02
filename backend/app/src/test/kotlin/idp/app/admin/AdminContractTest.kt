package idp.app.admin

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.MultipartForm
import idp.app.login.Reply
import idp.app.login.text
import idp.app.product.Products
import idp.audience.admin.application.query.AccountsAddress
import idp.audience.admin.application.query.EntitlementsResponse
import idp.audience.admin.web.ImportIssueKind
import idp.audience.admin.web.ImportReason
import idp.audience.admin.web.ImportStatus
import idp.audience.admin.web.ProvisioningFault
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.identity.application.ImportProblem
import idp.identity.application.UserImportReason
import idp.identity.application.UserImportService
import idp.identity.application.UserImportStatus
import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.testing.OpenApiContract
import idp.sharedkernel.testing.asMap
import idp.sharedkernel.testing.mappedOperations
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.util.UUID

private const val USERS = "/api/admin/users"
private const val INVITATION = "/api/admin/users/{id}/invitation"
private const val ACTIVATION_LINKS = "/api/admin/users/activation-links"
private const val RESET_LINK = "/api/admin/users/{id}/reset-link"
private const val USERNAME = "/api/admin/users/{id}/username"
private const val EMAIL = "/api/admin/users/{id}/email"
private const val ROLE = "/api/admin/users/{id}/role"
private const val BLOCK = "/api/admin/users/{id}/block"
private const val UNBLOCK = "/api/admin/users/{id}/unblock"
private const val MFA_RESET = "/api/admin/users/{id}/mfa-reset"
private const val USER = "/api/admin/users/{id}"
private const val USER_SESSIONS = "/api/admin/users/{id}/sessions"
private const val ALL_SESSIONS = "/api/admin/sessions"
private const val SEARCH = "/api/admin/users/search"
private const val POLICY = "/api/admin/policy"
private const val POLICY_RESET = "/api/admin/policy/reset"
private const val ENTITLEMENTS = "/api/admin/entitlements"
private const val SPS = "/api/admin/service-providers"
private const val SP = "/api/admin/service-providers/{id}"
private const val SP_SETTINGS = "/api/admin/service-providers/{id}/settings"
private const val SP_USERS = "/api/admin/service-providers/{id}/users"
private const val SP_REMOVAL = "/api/admin/service-providers/{id}/users/removal"
private const val GROUPS = "/api/admin/groups"
private const val GROUP = "/api/admin/groups/{id}"
private const val MEMBERS = "/api/admin/groups/{id}/members"
private const val LEAVING = "/api/admin/groups/{id}/members/removal"
private const val SP_GROUPS = "/api/admin/service-providers/{id}/groups"
private const val SP_GROUP_REMOVAL = "/api/admin/service-providers/{id}/groups/removal"
private const val DIRECTORY = "/api/admin/directory"
private const val TOKENS = "/api/admin/directory/tokens"
private const val TOKEN = "/api/admin/directory/tokens/{id}"
private const val DISCONNECTION = "/api/admin/directory/disconnection"
private const val IMPORTS = "/api/admin/user-imports"
private const val CONFIRMATION = "/api/admin/user-imports/{id}/confirmation"
private const val CANCELLATION = "/api/admin/user-imports/{id}/cancellation"
private const val PROVISIONING = "/api/admin/service-providers/{id}/provisioning"
private const val PROVISIONING_CHECK = "/api/admin/service-providers/{id}/provisioning/check"
private const val ACTIVATION = "/api/admin/service-providers/{id}/provisioning/activation"
private const val PAUSE = "/api/admin/service-providers/{id}/provisioning/pause"
private const val FULL_SYNC = "/api/admin/service-providers/{id}/provisioning/sync"
private const val KEYS = "/api/admin/signing-keys"
private const val ROTATION = "/api/admin/signing-keys/rotation"
private const val COMPLETION = "/api/admin/signing-keys/rotation/completion"
private const val AUDIT = "/api/admin/audit"
private const val ADMIN = " /api/admin/"
private const val ETAG = "ETag"
private const val IF_MATCH = "If-Match"
private const val GET = "GET"
private const val POST = "POST"
private const val PUT = "PUT"
private const val DELETE = "DELETE"

private fun String.of(id: Any) = replace("{id}", "$id")

class AdminContractTest :
    FunSpec({
        val contract = OpenApiContract(File("../../contracts/openapi/admin.yaml"))
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s")

        afterSpec { application.close() }

        /** A refusal may come without the body its status can carry: only the one for an aged login has it. */
        fun Reply.conforms(
            method: String,
            template: String,
        ): Reply {
            contract.statuses(method, template) shouldContain status
            if (status < 300 || body.isNotEmpty()) {
                contract.responseSchema(method, template, status)?.let { contract.shouldMatch(json(), it) }
            }
            return this
        }

        fun requestFields(
            method: String,
            template: String,
        ) = contract.requestSchema(method, template)["properties"].asMap().keys

        fun admin(name: String) = environment.signedIn(application, "$name@acme.test")

        fun member(name: String) = environment.signedIn(application, "$name@acme.test", role = UserRole.USER)

        test("the controller and the contract list the same operations") {
            mappedOperations(application).filter { ADMIN in it }.toSet() shouldBe contract.operations
        }

        test("the request bodies name what the controller reads") {
            requestFields(POST, USERS) shouldBe setOf("email", "username", "name", "role", "groupIds")
            requestFields(POST, ACTIVATION_LINKS) shouldBe setOf("userIds")
            requestFields(PUT, USERNAME) shouldBe setOf("username")
            requestFields(PUT, ROLE) shouldBe setOf("role")
            requestFields(POST, SEARCH) shouldBe setOf("login")
            requestFields(PUT, POLICY) shouldBe setOf("mfaForUsers", "passkeyRequired", "sessionIdleSeconds", "sessionAbsoluteSeconds")
            requestFields(PUT, SP_SETTINGS) shouldBe setOf("nameIdFormat", "signedPart", "signatureAlgorithm", "attributes")
            requestFields(POST, SP_USERS) shouldBe setOf("userIds")
            requestFields(PUT, PROVISIONING) shouldBe setOf("url", "token")
            requestFields(POST, SP_REMOVAL) shouldBe setOf("userIds")
            requestFields(POST, GROUPS) shouldBe setOf("name", "description")
            requestFields(POST, TOKENS) shouldBe setOf("name", "days")
            requestFields(PUT, GROUP) shouldBe setOf("name", "description")
            listOf(MEMBERS, LEAVING).forEach { requestFields(POST, it) shouldBe setOf("userIds") }
            listOf(SP_GROUPS, SP_GROUP_REMOVAL).forEach { requestFields(POST, it) shouldBe setOf("groupIds") }
        }

        test("the query of the journal names what the controller reads") {
            contract.queryParameters(GET, AUDIT) shouldBe
                setOf("limit", "before", "beforeId", "targetType", "targetId", "personId", "kind", "from", "until", "reference")
            listOf(MEMBERS, SP_USERS).forEach { contract.queryParameters(GET, it) shouldBe setOf("after") }
            contract.queryParameters(GET, USERS) shouldBe
                setOf("limit", "offset", "role", "status", "groupId", "serviceProviderId", "activationLink")
        }

        test("the list of users conforms with everybody inside, also when refused") {
            val (browser, _) = admin("contract-list-reader")
            val (ordinary, _) = member("contract-list-onlooker")

            val page = browser.get("$USERS?limit=1").conforms(GET, USERS)
            page.status shouldBe 200
            contract.shouldMatch(
                page
                    .json()
                    .get("users")
                    .values()
                    .single(),
                contract.schema("ListedUser"),
            )
            browser.get("$USERS?status=BLOCKED").conforms(GET, USERS).status shouldBe 200
            browser.get("$USERS?limit=0").conforms(GET, USERS).status shouldBe 400
            browser.get("$USERS?groupId=${UUID.randomUUID()}").conforms(GET, USERS).status shouldBe 404
            ordinary.get(USERS).conforms(GET, USERS).status shouldBe 403
            Browser(application).get(USERS).conforms(GET, USERS).status shouldBe 401
        }

        test("the journal conforms with every record inside, also when refused") {
            val (browser, _) = admin("contract-journal-reader")
            val (_, erased) = member("contract-journal-erased")
            val (ordinary, _) = member("contract-journal-onlooker")
            browser.delete(USER.of(erased)).status shouldBe 204
            val entry = contract.schema("AuditEntry")

            val page = browser.get("$AUDIT?limit=5").conforms(GET, AUDIT)
            page.status shouldBe 200
            val entries = page.json().get("entries").values()
            entries.forEach { contract.shouldMatch(it, entry) }
            contract.shouldMatch(page.json().get("next"), contract.schema("AuditCursor"))
            val about = browser.get("$AUDIT?targetType=USER&targetId=$erased&limit=100").conforms(GET, AUDIT)
            val records = about.json().get("entries").values()
            records.forEach { contract.shouldMatch(it, entry) }
            records.map { it.get("ip").isNull to it.get("details").isNull } shouldContain (true to true)
            records.map { it.text("actorType") } shouldContain "SYSTEM"
            about.json().get("next").isNull shouldBe true
            browser.get("$AUDIT?limit=0").conforms(GET, AUDIT).status shouldBe 400
            browser.get("$AUDIT?targetType=USER").conforms(GET, AUDIT).status shouldBe 400
            ordinary.get(AUDIT).conforms(GET, AUDIT).status shouldBe 403
            Browser(application).get(AUDIT).conforms(GET, AUDIT).status shouldBe 401
        }

        test("the Service Providers conform, also when refused") {
            val (browser, admin) = admin("contract-sp-admin")
            val (ordinary, user) = member("contract-sp-member")
            val content = TestSp("https://contract-sp-${UUID.randomUUID()}.example/saml").metadata().toByteArray()

            val created = browser.multipart(SPS, metadataForm("Contract", content)).conforms(POST, SPS)
            created.status shouldBe 201
            val id = created.json().text("id")
            browser.multipart(SPS, metadataForm("Again", content)).conforms(POST, SPS).status shouldBe 409
            browser.multipart(SPS, metadataForm("Broken", "<x/>".toByteArray())).conforms(POST, SPS).status shouldBe 422
            browser.multipart(SPS, MultipartForm().field("name", "Fileless")).conforms(POST, SPS).status shouldBe 400
            browser.post(SPS, "{}").conforms(POST, SPS).status shouldBe 415
            browser.get(SPS).conforms(GET, SPS).status shouldBe 200
            val read = browser.get(SP.of(id)).conforms(GET, SP)
            read.status shouldBe 200
            val etag = read.header(ETAG).shouldNotBeNull()
            val body = spSettingsBody(attributes = listOf("EMAIL"))
            val saved = browser.put(SP_SETTINGS.of(id), body, IF_MATCH, etag).conforms(PUT, SP_SETTINGS)
            saved.status shouldBe 204
            contract.responseHeaders(PUT, SP_SETTINGS, 204).forEach { saved.header(it).shouldNotBeNull() }
            browser.put(SP_SETTINGS.of(id), body, IF_MATCH, etag).conforms(PUT, SP_SETTINGS).status shouldBe 412
            browser.put(SP_SETTINGS.of(id), body).conforms(PUT, SP_SETTINGS).status shouldBe 428
            browser.put(SP_SETTINGS.of(id), "{}", IF_MATCH, etag).conforms(PUT, SP_SETTINGS).status shouldBe 400
            browser.post(SP_USERS.of(id), usersBody(user)).conforms(POST, SP_USERS).status shouldBe 204
            browser.post(SP_USERS.of(id), usersBody(UUID.randomUUID())).conforms(POST, SP_USERS).status shouldBe 404
            browser.post(SP_USERS.of(id), usersBody()).conforms(POST, SP_USERS).status shouldBe 400
            val assigned = browser.get(SP_USERS.of(id)).conforms(GET, SP_USERS)
            assigned.status shouldBe 200
            assigned.json().get("users").size() shouldBe 1
            browser.post(SP_REMOVAL.of(id), usersBody(user)).conforms(POST, SP_REMOVAL).status shouldBe 204
            browser.post(SP_REMOVAL.of(UUID.randomUUID()), usersBody(user)).conforms(POST, SP_REMOVAL).status shouldBe 404
            ordinary.get(SPS).conforms(GET, SPS).status shouldBe 403
            ordinary.get(SP.of(id)).conforms(GET, SP).status shouldBe 403
            ordinary.delete(SP.of(id)).conforms(DELETE, SP).status shouldBe 403
            Browser(application).get(SP_USERS.of(id)).conforms(GET, SP_USERS).status shouldBe 401
            browser.get(SP.of(UUID.randomUUID())).conforms(GET, SP).status shouldBe 404
            environment.age(admin)
            browser.delete(SP.of(id)).conforms(DELETE, SP).status shouldBe 403
        }

        test("the groups conform, also when refused") {
            val (browser, admin) = admin("contract-grouper")
            val (ordinary, user) = member("contract-grouped")
            val content = TestSp("https://contract-groups-${UUID.randomUUID()}.example/saml").metadata().toByteArray()
            val sp = browser.multipart(SPS, metadataForm("Grouped", content)).json().text("id")

            val id =
                browser
                    .post(GROUPS, groupBody("Contract"))
                    .conforms(POST, GROUPS)
                    .json()
                    .text("id")
            browser.post(GROUPS, groupBody("contract")).conforms(POST, GROUPS).status shouldBe 409
            browser.post(GROUPS, groupBody("")).conforms(POST, GROUPS).status shouldBe 422
            browser.post(GROUPS, "{}").conforms(POST, GROUPS).status shouldBe 400
            browser.post(MEMBERS.of(id), usersBody(user)).conforms(POST, MEMBERS).status shouldBe 204
            browser.post(MEMBERS.of(id), usersBody(UUID.randomUUID())).conforms(POST, MEMBERS).status shouldBe 404
            browser.post(SP_GROUPS.of(sp), groupsBody(id)).conforms(POST, SP_GROUPS).status shouldBe 204
            browser.post(SP_GROUPS.of(sp), groupsBody(UUID.randomUUID())).conforms(POST, SP_GROUPS).status shouldBe 404
            browser.get(GROUPS).conforms(GET, GROUPS).status shouldBe 200
            browser.get(SP_GROUPS.of(sp)).conforms(GET, SP_GROUPS).status shouldBe 200
            browser.get(MEMBERS.of(id)).conforms(GET, MEMBERS).status shouldBe 200
            browser.get(MEMBERS.of(id) + "?after=x").conforms(GET, MEMBERS).status shouldBe 400
            browser.get(USER.of(user)).conforms(GET, USER).status shouldBe 200
            val read = browser.get(GROUP.of(id)).conforms(GET, GROUP)
            contract.responseHeaders(GET, GROUP, 200).forEach { read.header(it).shouldNotBeNull() }
            val etag = read.header(ETAG).shouldNotBeNull()
            val saved = browser.put(GROUP.of(id), groupBody("Contract", "Signed"), IF_MATCH, etag).conforms(PUT, GROUP)
            saved.status shouldBe 204
            saved.header(ETAG).shouldNotBeNull()
            browser.put(GROUP.of(id), groupBody("Other"), IF_MATCH, etag).conforms(PUT, GROUP).status shouldBe 412
            browser.put(GROUP.of(id), groupBody("Other")).conforms(PUT, GROUP).status shouldBe 428
            ordinary.get(GROUPS).conforms(GET, GROUPS).status shouldBe 403
            Browser(application).get(GROUP.of(id)).conforms(GET, GROUP).status shouldBe 401
            browser.post(LEAVING.of(id), usersBody(user)).conforms(POST, LEAVING).status shouldBe 204
            browser.post(SP_GROUP_REMOVAL.of(sp), groupsBody(id)).conforms(POST, SP_GROUP_REMOVAL).status shouldBe 204
            browser.delete(GROUP.of(id)).conforms(DELETE, GROUP).status shouldBe 204
            browser.delete(GROUP.of(id)).conforms(DELETE, GROUP).status shouldBe 404
            environment.age(admin)
            browser.delete(GROUP.of(id)).conforms(DELETE, GROUP).status shouldBe 403
        }

        test("the directory conforms, also when refused") {
            val (browser, admin) = admin("contract-directory")
            val (ordinary, _) = member("contract-directory-onlooker")

            val id =
                browser
                    .post(TOKENS, """{"name":"Okta","days":30}""")
                    .conforms(POST, TOKENS)
                    .json()
                    .text("id")
            browser.post(TOKENS, """{"name":"Okta","days":0}""").conforms(POST, TOKENS).status shouldBe 422
            browser.post(TOKENS, "{}").conforms(POST, TOKENS).status shouldBe 400
            browser.get(DIRECTORY).conforms(GET, DIRECTORY).status shouldBe 200
            ordinary.get(DIRECTORY).conforms(GET, DIRECTORY).status shouldBe 403
            Browser(application).get(DIRECTORY).conforms(GET, DIRECTORY).status shouldBe 401
            browser.delete(TOKEN.of(id)).conforms(DELETE, TOKEN).status shouldBe 204
            browser.delete(TOKEN.of(id)).conforms(DELETE, TOKEN).status shouldBe 404
            browser.post(DISCONNECTION).conforms(POST, DISCONNECTION).status shouldBe 204
            environment.age(admin)
            browser.post(DISCONNECTION).conforms(POST, DISCONNECTION).status shouldBe 403
            browser.post(TOKENS, """{"name":"Late","days":30}""").conforms(POST, TOKENS).status shouldBe 403
        }

        test("an import of users conforms in every state, also when refused") {
            val (browser, admin) = admin("contract-importer")
            val (ordinary, _) = member("contract-import-onlooker")
            val imports = application.getBean(UserImportService::class.java)

            fun reported() =
                browser
                    .get(IMPORTS)
                    .conforms(GET, IMPORTS)
                    .also { it.status shouldBe 200 }
                    .json()
                    .get("latest")
            reported().isNull shouldBe true
            browser.multipart(IMPORTS, MultipartForm().field("name", "Fileless")).conforms(POST, IMPORTS).status shouldBe 400
            browser.multipart(IMPORTS, usersForm("")).conforms(POST, IMPORTS).status shouldBe 422
            browser.post(IMPORTS, "{}").conforms(POST, IMPORTS).status shouldBe 415

            val created = browser.multipart(IMPORTS, usersForm("email,groups\ncontract-imported@acme.test,Imported\nnobody,\n"))
            val id = created.conforms(POST, IMPORTS).json().text("id")
            reported().text("status") shouldBe "CHECKING"
            browser.multipart(IMPORTS, usersForm("email\n")).conforms(POST, IMPORTS).status shouldBe 409
            browser.post(CONFIRMATION.of(id)).conforms(POST, CONFIRMATION).status shouldBe 409
            environment.acme.acting { imports.check(UUID.fromString(id), 0) }
            reported().text("status") shouldBe "READY"
            ordinary.post(CONFIRMATION.of(id)).conforms(POST, CONFIRMATION).status shouldBe 403
            browser.post(CONFIRMATION.of(id)).conforms(POST, CONFIRMATION).status shouldBe 204
            browser.post(CONFIRMATION.of(UUID.randomUUID())).conforms(POST, CONFIRMATION).status shouldBe 404
            browser.post(CONFIRMATION.of("nonsense")).conforms(POST, CONFIRMATION).status shouldBe 400
            environment.acme.acting { imports.applyNext(UUID.fromString(id), 2) }
            reported().text("status") shouldBe "DONE"
            browser.post(CANCELLATION.of(id)).conforms(POST, CANCELLATION).status shouldBe 409
            browser.post(CANCELLATION.of(UUID.randomUUID())).conforms(POST, CANCELLATION).status shouldBe 404

            val unread = browser.multipart(IMPORTS, usersForm("mail\n")).json().text("id")
            environment.acme.acting { imports.check(UUID.fromString(unread), 0) }
            reported().text("reason") shouldBe "HEADER"
            val last = browser.multipart(IMPORTS, usersForm("email\n")).json().text("id")
            browser.post(CANCELLATION.of(last)).conforms(POST, CANCELLATION).status shouldBe 204
            reported().text("status") shouldBe "CANCELLED"

            ordinary.get(IMPORTS).conforms(GET, IMPORTS).status shouldBe 403
            Browser(application).get(IMPORTS).conforms(GET, IMPORTS).status shouldBe 401
            environment.age(admin)
            browser.multipart(IMPORTS, usersForm("email\n")).conforms(POST, IMPORTS).status shouldBe 403
        }

        test("provisioning conforms in every state, also when refused") {
            val (browser, admin) = admin("contract-provisioner")
            val (ordinary, user) = member("contract-provisioned")
            val content = TestSp("https://contract-scim-${UUID.randomUUID()}.example/saml").metadata().toByteArray()
            val sp = browser.multipart(SPS, metadataForm("Provisioned", content)).json().text("id")
            browser.post(SP_USERS.of(sp), usersBody(user)).status shouldBe 204
            val body = """{"url":"https://service.example/scim","token":"secret"}"""

            fun read() =
                browser
                    .get(PROVISIONING.of(sp))
                    .conforms(GET, PROVISIONING)
                    .also { it.status shouldBe 200 }
                    .json()
            read().run { get("connection").isNull to get("people").asInt() } shouldBe (true to 1)
            val calls = listOf(PROVISIONING_CHECK, ACTIVATION, PAUSE, FULL_SYNC)
            calls.forEach { browser.post(it.of(sp)).conforms(POST, it).status shouldBe 404 }
            browser.delete(PROVISIONING.of(sp)).conforms(DELETE, PROVISIONING).status shouldBe 404
            browser.put(PROVISIONING.of(sp), "{}").conforms(PUT, PROVISIONING).status shouldBe 400
            browser.put(PROVISIONING.of(sp), body.replace("https", "http")).conforms(PUT, PROVISIONING).status shouldBe 422
            browser.put(PROVISIONING.of(UUID.randomUUID()), body).conforms(PUT, PROVISIONING).status shouldBe 404

            browser.put(PROVISIONING.of(sp), body).conforms(PUT, PROVISIONING).status shouldBe 204
            read()
            browser.post(ACTIVATION.of(sp)).conforms(POST, ACTIVATION).status shouldBe 409
            browser.post(FULL_SYNC.of(sp)).conforms(POST, FULL_SYNC).status shouldBe 409
            val product = Products(environment, application).ready("Contract product")
            val silent = environment.acme.acting { application.getBean(FederationService::class.java).runningProduct(product.id) }
            listOf(ACTIVATION to POST, PROVISIONING to PUT).forEach { (path, method) ->
                val reply = if (method == PUT) browser.put(path.of(silent!!), body) else browser.post(path.of(silent!!))
                reply.conforms(method, path).status shouldBe 409
            }
            browser.get(PROVISIONING.of(silent!!)).conforms(GET, PROVISIONING).status shouldBe 200
            environment.sql.update(
                "UPDATE ${environment.acme.table("scim_connections")} SET checked_at = now(), problem = 'TLS', problem_since = now()",
            )
            val nameless = with(environment) { application.user(email = null, username = "contract-unprovisioned") }
            mapOf(user to "REFUSED", nameless to "NO_EMAIL").forEach { (person, problem) ->
                environment.sql.update(
                    "INSERT INTO ${environment.acme.table("scim_accounts")} (sp_id, user_id, active, revision, problem, problem_step) " +
                        "VALUES (?, ?, false, 0, ?, 'CREATE')",
                    UUID.fromString(sp),
                    person,
                    problem,
                )
            }
            read()
                .get("connection")
                .get("problems")
                .values()
                .map { it.text("problem") }
                .toSet() shouldBe setOf("REFUSED", "NO_EMAIL")
            listOf(ACTIVATION, FULL_SYNC, PAUSE, PROVISIONING_CHECK).forEach {
                browser.post(it.of(sp)).conforms(POST, it).status shouldBe
                    204
            }

            ordinary.get(PROVISIONING.of(sp)).conforms(GET, PROVISIONING).status shouldBe 403
            Browser(application).get(PROVISIONING.of(sp)).conforms(GET, PROVISIONING).status shouldBe 401
            browser.get(PROVISIONING.of(UUID.randomUUID())).conforms(GET, PROVISIONING).status shouldBe 404
            browser.get(PROVISIONING.of("nonsense")).conforms(GET, PROVISIONING).status shouldBe 400
            environment.age(admin)
            browser.put(PROVISIONING.of(sp), body).conforms(PUT, PROVISIONING).status shouldBe 403
            calls.forEach { browser.post(it.of(sp)).conforms(POST, it).status shouldBe 403 }
            browser.delete(PROVISIONING.of(sp)).conforms(DELETE, PROVISIONING).status shouldBe 403
        }

        test("the problems of provisioning in the contract are those of the code") {
            fun enumOf(schema: String) = contract.schema(schema)["properties"].asMap()["problem"].asMap()["enum"]

            enumOf("ProvisioningState") shouldBe ProvisioningProblem.entries.map { it.name } + null
            contract.schema("Provisioning")["properties"].asMap()["address"].asMap()["enum"] shouldBe
                AccountsAddress.entries.map { it.name }
            enumOf("AccountProblem") shouldBe ProvisioningProblem.entries.map { it.name }
            ProvisioningFault.entries.map { it.name } shouldBe ProvisioningProblem.entries.map { it.name }
        }

        test("the reasons, states and problems of an import in the contract are those of the code") {
            fun enumOf(
                schema: String,
                property: String,
            ) = contract.schema(schema)["properties"].asMap()[property].asMap()["enum"]

            enumOf("UserImport", "status") shouldBe UserImportStatus.entries.map { it.name }
            enumOf("UserImport", "reason") shouldBe UserImportReason.entries.map { it.name } + null
            enumOf("UserImportIssue", "problem") shouldBe ImportProblem.entries.map { it.name }
            ImportStatus.entries.map { it.name } shouldBe UserImportStatus.entries.map { it.name }
            ImportReason.entries.map { it.name } shouldBe UserImportReason.entries.map { it.name }
            ImportIssueKind.entries.map { it.name } shouldBe ImportProblem.entries.map { it.name }
        }

        test("removing a Service Provider conforms") {
            val (browser, _) = admin("contract-sp-remover")
            val content = TestSp("https://contract-removed-${UUID.randomUUID()}.example/saml").metadata().toByteArray()
            val id = browser.multipart(SPS, metadataForm("Removed", content)).json().text("id")

            browser.delete(SP.of(id)).conforms(DELETE, SP).status shouldBe 204
            browser.delete(SP.of(id)).conforms(DELETE, SP).status shouldBe 404
            browser.delete(SP.of("nonsense")).conforms(DELETE, SP).status shouldBe 400
        }

        test("the signing keys conform, also when refused") {
            val (browser, admin) = admin("contract-key-rotator")
            val (ordinary, _) = member("contract-key-onlooker")
            environment.acme.acting { application.getBean(FederationService::class.java).createIdentity(environment.acme.host) }

            val keys = browser.get(KEYS).conforms(GET, KEYS)
            keys.status shouldBe 200
            keys.json().get("keys").size() shouldBe 1
            browser.post(COMPLETION).conforms(POST, COMPLETION).status shouldBe 409
            browser.post(ROTATION).conforms(POST, ROTATION).status shouldBe 201
            browser.post(ROTATION).conforms(POST, ROTATION).status shouldBe 409
            val rotating = browser.get(KEYS).conforms(GET, KEYS)
            rotating.json().get("keys").size() shouldBe 2
            ordinary.get(KEYS).conforms(GET, KEYS).status shouldBe 403
            ordinary.post(ROTATION).conforms(POST, ROTATION).status shouldBe 403
            ordinary.post(COMPLETION).conforms(POST, COMPLETION).status shouldBe 403
            Browser(application).post(ROTATION).conforms(POST, ROTATION).status shouldBe 401
            browser.post(COMPLETION).conforms(POST, COMPLETION).status shouldBe 204
            environment.age(admin)
            browser.post(ROTATION).conforms(POST, ROTATION).status shouldBe 201
            browser.post(COMPLETION).conforms(POST, COMPLETION).status shouldBe 403
        }

        test("searching conforms, also when refused") {
            val (browser, _) = admin("contract-searcher")
            val (ordinary, target) = member("contract-sought")

            val found = browser.post(SEARCH, searchBody("contract-sought@acme.test")).conforms(POST, SEARCH)
            found.status shouldBe 200
            found.json().get("users").values().single().run {
                propertyNames().toSet() shouldBe setOf("id", "role", "status")
                text("id") shouldBe "$target"
            }
            val none = browser.post(SEARCH, searchBody("nobody@acme.test")).conforms(POST, SEARCH)
            none.json().get("users").size() shouldBe 0
            browser.post(SEARCH, "{}").conforms(POST, SEARCH).status shouldBe 400
            browser.post(SEARCH, searchBody("x"), echoCsrf = false).conforms(POST, SEARCH).status shouldBe 403
            ordinary.post(SEARCH, searchBody("x")).conforms(POST, SEARCH).status shouldBe 403
            Browser(application).post(SEARCH, searchBody("x")).conforms(POST, SEARCH).status shouldBe 401
        }

        test("the policy conforms with its ETag, also when refused") {
            val (browser, admin) = admin("contract-policy")
            val (ordinary, _) = member("contract-policy-onlooker")

            val read = browser.get(POLICY).conforms(GET, POLICY)
            read.status shouldBe 200
            contract.responseHeaders(GET, POLICY, 200).forEach { read.header(it).shouldNotBeNull() }
            val etag = read.header(ETAG).shouldNotBeNull()
            val saved = browser.put(POLICY, policyBody(idleSeconds = 1200), IF_MATCH, etag).conforms(PUT, POLICY)
            saved.status shouldBe 204
            contract.responseHeaders(PUT, POLICY, 204).forEach { saved.header(it).shouldNotBeNull() }
            browser.put(POLICY, policyBody(), IF_MATCH, etag).conforms(PUT, POLICY).status shouldBe 412
            browser.put(POLICY, policyBody()).conforms(PUT, POLICY).status shouldBe 428
            browser.put(POLICY, "{}", IF_MATCH, etag).conforms(PUT, POLICY).status shouldBe 400
            val current = saved.header(ETAG).shouldNotBeNull()
            browser.put(POLICY, policyBody(idleSeconds = 7200), IF_MATCH, current).conforms(PUT, POLICY).status shouldBe 422
            ordinary.get(POLICY).conforms(GET, POLICY).status shouldBe 403
            ordinary.put(POLICY, policyBody(), IF_MATCH, current).conforms(PUT, POLICY).status shouldBe 403
            Browser(application).get(POLICY).conforms(GET, POLICY).status shouldBe 401
            browser.put(POLICY, policyBody(), IF_MATCH, current).conforms(PUT, POLICY).status shouldBe 204
            environment.age(admin)
            browser.put(POLICY, policyBody(idleSeconds = 1200), IF_MATCH, current).conforms(PUT, POLICY).status shouldBe 403
        }

        test("the policy reset conforms with its ETag, also when refused") {
            val (browser, admin) = admin("contract-policy-resetter")
            val (ordinary, _) = member("contract-policy-reset-onlooker")
            val etag = browser.get(POLICY).header(ETAG).shouldNotBeNull()

            val reset = browser.post(POLICY_RESET, null, IF_MATCH, etag).conforms(POST, POLICY_RESET)
            reset.status shouldBe 204
            contract.responseHeaders(POST, POLICY_RESET, 204).forEach { reset.header(it).shouldNotBeNull() }
            val current = reset.header(ETAG).shouldNotBeNull()
            browser.put(POLICY, policyBody(), IF_MATCH, current).status shouldBe 204
            browser.post(POLICY_RESET, null, IF_MATCH, current).conforms(POST, POLICY_RESET).status shouldBe 412
            browser.post(POLICY_RESET).conforms(POST, POLICY_RESET).status shouldBe 428
            ordinary.post(POLICY_RESET, null, IF_MATCH, current).conforms(POST, POLICY_RESET).status shouldBe 403
            Browser(application).post(POLICY_RESET, null, IF_MATCH, current).conforms(POST, POLICY_RESET).status shouldBe 401
            environment.age(admin)
            val aged = browser.post(POLICY_RESET, null, IF_MATCH, browser.get(POLICY).header(ETAG)!!).conforms(POST, POLICY_RESET)
            aged.status shouldBe 403
            aged.json().text("error") shouldBe "reauthentication_required"
        }

        test("the entitlements conform on each plan, also when refused") {
            val (browser, _) = admin("contract-entitlements")
            val (ordinary, _) = member("contract-entitlements-onlooker")

            try {
                listOf(Plan.HUB, Plan.FREE).forEach { plan ->
                    environment.entitle(environment.acme, plan)
                    val reply = browser.get(ENTITLEMENTS).conforms(GET, ENTITLEMENTS)
                    reply.status shouldBe 200
                    withClue("$plan without a sales contact") { reply.json().get("salesContact").isNull shouldBe true }
                }
                ordinary.get(ENTITLEMENTS).conforms(GET, ENTITLEMENTS).status shouldBe 403
                Browser(application).get(ENTITLEMENTS).conforms(GET, ENTITLEMENTS).status shouldBe 401
            } finally {
                environment.entitle(environment.acme, Plan.HUB)
            }
        }

        test("the entitlements with a sales contact conform") {
            val entitlements =
                EntitlementsResponse(
                    Plan.FREE,
                    emptyList(),
                    mapOf(Limit.MAX_USERS to 100L),
                    mapOf(Limit.MAX_USERS to 1L),
                    "mailto:sales@acme.test",
                )
            val body = application.getBean(JsonMapper::class.java).valueToTree<JsonNode>(entitlements)

            contract.shouldMatch(body, contract.responseSchema(GET, ENTITLEMENTS, 200).shouldNotBeNull())
            body.get("salesContact").asString() shouldBe "mailto:sales@acme.test"
        }

        test("the plans and limits of the contract are those of the code") {
            val entitlements = contract.schema("Entitlements")["properties"].asMap()
            entitlements["plan"].asMap()["enum"] shouldBe Plan.entries.map { it.name }
            listOf("limits", "usage").forEach {
                entitlements[it].asMap()["properties"].asMap().keys shouldBe Limit.entries.map { limit -> limit.name }.toSet()
            }
        }

        test("the features of the contract are the features of the plans") {
            contract.schema("Feature")["enum"] shouldBe Feature.entries.map { it.name }
        }

        test("a refusal for the plan conforms on every paid operation") {
            val (browser, _) = admin("contract-free-admin")
            val id = UUID.randomUUID()
            val version = "\"1\""
            val content = TestSp("https://contract-free-${UUID.randomUUID()}.example/saml").metadata().toByteArray()
            environment.entitle(environment.acme, Plan.FREE)
            try {
                listOf(
                    Triple(POST, USERS, Feature.CONSOLE_USERS) to
                        { browser.post(USERS, inviteBody("contract-free@acme.test", UserRole.USER)) },
                    Triple(PUT, USERNAME, Feature.CONSOLE_USERS) to { browser.put(USERNAME.of(id), usernameBody("contract-free")) },
                    Triple(PUT, ROLE, Feature.CONSOLE_USERS) to { browser.put(ROLE.of(id), roleBody(UserRole.TENANT_ADMIN)) },
                    Triple(POST, SP_USERS, Feature.CONSOLE_USERS) to { browser.post(SP_USERS.of(id), usersBody(id)) },
                    Triple(POST, SPS, Feature.CUSTOM_APPS) to { browser.multipart(SPS, metadataForm("Free", content)) },
                    Triple(PUT, SP_SETTINGS, Feature.CUSTOM_APPS) to
                        { browser.put(SP_SETTINGS.of(id), spSettingsBody(), IF_MATCH, version) },
                    Triple(POST, TOKENS, Feature.DIRECTORY_IMPORT) to { browser.post(TOKENS, """{"name":"Free","days":30}""") },
                    Triple(POST, IMPORTS, Feature.DIRECTORY_IMPORT) to { browser.multipart(IMPORTS, usersForm("email\n")) },
                    Triple(POST, CONFIRMATION, Feature.DIRECTORY_IMPORT) to { browser.post(CONFIRMATION.of(id)) },
                    Triple(POST, GROUPS, Feature.GROUPS) to { browser.post(GROUPS, groupBody("Free")) },
                    Triple(PUT, GROUP, Feature.GROUPS) to { browser.put(GROUP.of(id), groupBody("Free"), IF_MATCH, version) },
                    Triple(POST, MEMBERS, Feature.GROUPS) to { browser.post(MEMBERS.of(id), usersBody(id)) },
                    Triple(POST, SP_GROUPS, Feature.GROUPS) to { browser.post(SP_GROUPS.of(id), groupsBody(id)) },
                    Triple(PUT, POLICY, Feature.CUSTOM_POLICY) to { browser.put(POLICY, policyBody(), IF_MATCH, version) },
                ).forEach { (operation, call) ->
                    val (method, template, feature) = operation
                    val reply = call().conforms(method, template)
                    reply.status shouldBe 403
                    reply.json().text("error") shouldBe "feature_required"
                    reply.json().text("feature") shouldBe feature.name
                }
            } finally {
                environment.entitle(environment.acme, Plan.HUB)
            }
        }

        test("a refusal for the user limit conforms on inviting and unblocking") {
            val (browser, _) = admin("contract-full-admin")
            val (_, blocked) = member("contract-full-blocked")
            browser.post(BLOCK.of(blocked)).status shouldBe 204
            val limits = mapOf(Limit.MAX_USERS to environment.invitedOrActive())
            environment.entitle(environment.acme, Plan.FREE, Feature.CONSOLE_USERS, limits = limits)
            try {
                listOf(
                    (POST to USERS) to { browser.post(USERS, inviteBody("contract-full@acme.test", UserRole.USER)) },
                    (POST to UNBLOCK) to { browser.post(UNBLOCK.of(blocked)) },
                ).forEach { (operation, call) ->
                    val (method, template) = operation
                    val reply = call().conforms(method, template)
                    reply.status shouldBe 409
                    reply.json().text("error") shouldBe "user_limit_reached"
                }
            } finally {
                environment.entitle(environment.acme, Plan.HUB)
            }
        }

        test("the card conforms, also when refused") {
            val (browser, _) = admin("contract-card-reader")
            val (ordinary, target) = member("contract-carded")
            environment.acme.acting {
                val federation = application.getBean(FederationService::class.java)
                val metadata = TestSp("https://contract-card.example/saml").metadata().toByteArray()
                federation.assign(federation.registerServiceProvider("Wiki", metadata, Actor.System), listOf(target), Actor.System)
            }

            val card = browser.get(USER.of(target)).conforms(GET, USER)
            card.status shouldBe 200
            card.json().get("serviceProviders").size() shouldBe 1
            card.json().get("events").size() shouldNotBe 0
            browser.get(USER.of(UUID.randomUUID())).conforms(GET, USER).status shouldBe 404
            browser.get(USER.of("nonsense")).conforms(GET, USER).status shouldBe 400
            ordinary.get(USER.of(target)).conforms(GET, USER).status shouldBe 403
            Browser(application).get(USER.of(target)).conforms(GET, USER).status shouldBe 401
        }

        test("inviting and resending conform, also when refused") {
            val (browser, _) = admin("contract-inviter")
            val body = inviteBody("contract-invited@acme.test", UserRole.USER)

            val invited = browser.post(USERS, body).conforms(POST, USERS)
            invited.status shouldBe 201
            val id = invited.json().text("id")
            browser.post(USERS, body).conforms(POST, USERS).status shouldBe 422
            browser.post(USERS, "{}").conforms(POST, USERS).status shouldBe 400
            val lost = inviteBody("contract-lost@acme.test", UserRole.USER, UUID.randomUUID())
            browser.post(USERS, lost).conforms(POST, USERS).status shouldBe 404
            browser.post(USERS, body, echoCsrf = false).conforms(POST, USERS).status shouldBe 403
            Browser(application).post(USERS, body).conforms(POST, USERS).status shouldBe 401
            browser.post(INVITATION.of(id)).conforms(POST, INVITATION).status shouldBe 204
            browser.post(INVITATION.of("nonsense")).conforms(POST, INVITATION).status shouldBe 400
            browser.post(INVITATION.of(UUID.randomUUID())).conforms(POST, INVITATION).status shouldBe 404
            val (_, active) = member("contract-active")
            browser.post(INVITATION.of(active)).conforms(POST, INVITATION).status shouldBe 422
        }

        test("a user without an email conforms with their links and the username, also when refused") {
            val (browser, admin) = admin("contract-link-issuer")
            val (ordinary, mailed) = member("contract-mailed")
            val id =
                browser
                    .post(USERS, usernameInviteBody("contract-7", name = "Ada"))
                    .conforms(POST, USERS)
                    .json()
                    .text("id")
            val body = usersBody(id)

            browser.post(ACTIVATION_LINKS, body).conforms(POST, ACTIVATION_LINKS).status shouldBe 200
            browser.post(ACTIVATION_LINKS, usersBody()).conforms(POST, ACTIVATION_LINKS).status shouldBe 400
            browser.post(ACTIVATION_LINKS, usersBody(UUID.randomUUID())).conforms(POST, ACTIVATION_LINKS).status shouldBe 404
            browser.post(ACTIVATION_LINKS, usersBody(id, mailed)).conforms(POST, ACTIVATION_LINKS).status shouldBe 422
            ordinary.post(ACTIVATION_LINKS, body).conforms(POST, ACTIVATION_LINKS).status shouldBe 403
            Browser(application).post(ACTIVATION_LINKS, body).conforms(POST, ACTIVATION_LINKS).status shouldBe 401
            browser.get(USER.of(id)).conforms(GET, USER).status shouldBe 200
            listOf("MISSING", "LIVE").forEach { browser.get("$USERS?activationLink=$it").conforms(GET, USERS).status shouldBe 200 }
            browser.post(INVITATION.of(id)).conforms(POST, INVITATION).status shouldBe 422

            val active = with(environment) { application.user(email = null, username = "contract-8") }
            browser.post(RESET_LINK.of(active)).conforms(POST, RESET_LINK).status shouldBe 200
            browser.post(RESET_LINK.of("nonsense")).conforms(POST, RESET_LINK).status shouldBe 400
            browser.post(RESET_LINK.of(UUID.randomUUID())).conforms(POST, RESET_LINK).status shouldBe 404
            browser.post(RESET_LINK.of(mailed)).conforms(POST, RESET_LINK).status shouldBe 422
            ordinary.post(RESET_LINK.of(active)).conforms(POST, RESET_LINK).status shouldBe 403
            Browser(application).post(RESET_LINK.of(active)).conforms(POST, RESET_LINK).status shouldBe 401

            val username = usernameBody("contract-9")
            browser.put(USERNAME.of(active), username).conforms(PUT, USERNAME).status shouldBe 204
            browser.put(USERNAME.of(active), "{}").conforms(PUT, USERNAME).status shouldBe 400
            browser.put(USERNAME.of(UUID.randomUUID()), usernameBody("contract-10")).conforms(PUT, USERNAME).status shouldBe 404
            browser.put(USERNAME.of(id), username).conforms(PUT, USERNAME).status shouldBe 422
            ordinary.put(USERNAME.of(id), username).conforms(PUT, USERNAME).status shouldBe 403
            Browser(application).put(USERNAME.of(id), username).conforms(PUT, USERNAME).status shouldBe 401
            environment.manage(mailed)
            browser.put(USERNAME.of(mailed), usernameBody("contract-10")).conforms(PUT, USERNAME).status shouldBe 409

            environment.acme.acting {
                val identity = application.getBean(IdentityService::class.java)
                identity.requestEmailChange(active, "contract-added@acme.test", Actor.User(active))
                identity.confirmEmailChange(checkNotNull(identity.issueEmailChange(active, Actor.System)))
            }
            browser.get(USER.of(active)).conforms(GET, USER).status shouldBe 200
            ordinary.delete(EMAIL.of(active)).conforms(DELETE, EMAIL).status shouldBe 403
            Browser(application).delete(EMAIL.of(active)).conforms(DELETE, EMAIL).status shouldBe 401
            browser.delete(EMAIL.of(active)).conforms(DELETE, EMAIL).status shouldBe 204
            browser.delete(EMAIL.of(active)).conforms(DELETE, EMAIL).status shouldBe 422
            browser.delete(EMAIL.of(mailed)).conforms(DELETE, EMAIL).status shouldBe 409
            browser.delete(EMAIL.of(UUID.randomUUID())).conforms(DELETE, EMAIL).status shouldBe 404

            environment.age(admin)
            browser.post(ACTIVATION_LINKS, body).conforms(POST, ACTIVATION_LINKS).status shouldBe 403
            browser.post(RESET_LINK.of(active)).conforms(POST, RESET_LINK).status shouldBe 403
            browser.put(USERNAME.of(active), username).conforms(PUT, USERNAME).status shouldBe 403
            browser.delete(EMAIL.of(active)).conforms(DELETE, EMAIL).status shouldBe 403
        }

        test("the role, the block and the sessions conform, also when refused") {
            val (browser, _) = admin("contract-blocker")
            val (_, target) = member("contract-blocked")
            val (ordinary, _) = member("contract-ordinary")

            browser.put(ROLE.of(target), roleBody(UserRole.TENANT_ADMIN)).conforms(PUT, ROLE).status shouldBe 204
            browser.put(ROLE.of(target), "{}").conforms(PUT, ROLE).status shouldBe 400
            browser.put(ROLE.of(UUID.randomUUID()), roleBody(UserRole.USER)).conforms(PUT, ROLE).status shouldBe 404
            ordinary.put(ROLE.of(target), roleBody(UserRole.USER)).conforms(PUT, ROLE).status shouldBe 403
            browser.post(BLOCK.of(target)).conforms(POST, BLOCK).status shouldBe 204
            browser.post(BLOCK.of(target)).conforms(POST, BLOCK).status shouldBe 422
            browser.post(BLOCK.of(UUID.randomUUID())).conforms(POST, BLOCK).status shouldBe 404
            ordinary.post(BLOCK.of(target)).conforms(POST, BLOCK).status shouldBe 403
            browser.post(UNBLOCK.of(target)).conforms(POST, UNBLOCK).status shouldBe 204
            browser.post(UNBLOCK.of(target)).conforms(POST, UNBLOCK).status shouldBe 422
            browser.post(UNBLOCK.of(UUID.randomUUID())).conforms(POST, UNBLOCK).status shouldBe 404
            browser.delete(USER_SESSIONS.of(target)).conforms(DELETE, USER_SESSIONS).status shouldBe 204
            browser.delete(USER_SESSIONS.of(UUID.randomUUID())).conforms(DELETE, USER_SESSIONS).status shouldBe 404
            ordinary.delete(USER_SESSIONS.of(target)).conforms(DELETE, USER_SESSIONS).status shouldBe 403
            ordinary.delete(ALL_SESSIONS).conforms(DELETE, ALL_SESSIONS).status shouldBe 403
            Browser(application).delete(ALL_SESSIONS).conforms(DELETE, ALL_SESSIONS).status shouldBe 401
        }

        test("the reset and the erasure conform, also when refused for an aged login") {
            val (browser, admin) = admin("contract-eraser")
            val (_, target) = member("contract-erased")
            val (ordinary, _) = member("contract-onlooker")

            browser.post(MFA_RESET.of(target)).conforms(POST, MFA_RESET).status shouldBe 204
            browser.post(MFA_RESET.of(UUID.randomUUID())).conforms(POST, MFA_RESET).status shouldBe 404
            ordinary.post(MFA_RESET.of(target)).conforms(POST, MFA_RESET).status shouldBe 403
            browser.delete(USER.of(target)).conforms(DELETE, USER).status shouldBe 204
            browser.delete(USER.of(target)).conforms(DELETE, USER).status shouldBe 404
            ordinary.delete(USER.of(target)).conforms(DELETE, USER).status shouldBe 403
            environment.age(admin)
            browser.post(MFA_RESET.of(target)).conforms(POST, MFA_RESET).status shouldBe 403
            browser.delete(USER.of(target)).conforms(DELETE, USER).status shouldBe 403
            val invitation = inviteBody("contract-aged-invitee@acme.test", UserRole.TENANT_ADMIN)
            browser.post(USERS, invitation).conforms(POST, USERS).status shouldBe 403
            browser.put(ROLE.of(admin), roleBody(UserRole.USER)).conforms(PUT, ROLE).status shouldBe 403
        }

        test("ending every session of the tenant conforms") {
            val (browser, _) = admin("contract-panicker")

            browser.delete(ALL_SESSIONS).conforms(DELETE, ALL_SESSIONS).status shouldBe 204
            browser.delete(ALL_SESSIONS).conforms(DELETE, ALL_SESSIONS).status shouldBe 401
        }
    })
