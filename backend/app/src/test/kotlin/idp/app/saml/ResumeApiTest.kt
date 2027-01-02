package idp.app.saml

import idp.app.login.ACME
import idp.app.login.Browser
import idp.app.login.EMAIL
import idp.app.login.LoginEnvironment
import idp.app.login.PASSWORD
import idp.app.login.Reply
import idp.app.login.loginBody
import idp.app.login.passwordBody
import idp.app.login.text
import idp.federation.PPT
import idp.federation.REFEDS_MFA
import idp.federation.SP_ACS
import idp.federation.SP_ENTITY_ID
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.federation.application.NameIdFormat
import idp.federation.application.ProductSp
import idp.federation.application.SamlAttribute
import idp.federation.application.SpSettings
import idp.federation.authnRequest
import idp.federation.requestedContext
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.tenant.Plan
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.net.URI
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

private const val OUTSIDER = "grace.hopper@acme.test"
private const val SUCCESS = "urn:oasis:names:tc:SAML:2.0:status:Success"
private const val REQUEST_DENIED = "urn:oasis:names:tc:SAML:2.0:status:RequestDenied"
private val BOUNCE = Regex("""url=(/saml/sso/[0-9a-f-]{36})""")
private val FAILED = Regex("""^/login/failed\?reference=([2-9A-Z]{4}-[2-9A-Z]{4})$""")
private val NO_ACCESS = Regex("""^/login/no-access\?application=([0-9a-f-]{36})&reference=([2-9A-Z]{4}-[2-9A-Z]{4})&at=(\d+)$""")
private val NEEDS_EMAIL = Regex(NO_ACCESS.pattern.removeSuffix("$") + "&reason=email$")
private val FLOW = Regex("""^/login/\?flow=([0-9a-f-]{36})$""")

private fun Reply.samlResponse(): String {
    val value = Regex("""name="SAMLResponse" value="([^"]+)"""").find(body).shouldNotBeNull().groupValues[1]
    return String(Base64.getDecoder().decode(value))
}

private fun Reply.leadsTo(page: Regex): List<String> {
    status shouldBe 303
    body shouldBe ""
    header("Cache-Control") shouldBe "no-store"
    return page
        .find(header("Location").shouldNotBeNull())
        .shouldNotBeNull()
        .groupValues
        .drop(1)
}

private fun String.attribute(name: String): String = Regex("""$name="([^"]+)"""").find(this).shouldNotBeNull().groupValues[1]

private fun String.element(name: String): String =
    Regex("""<saml2?:$name[^>]*>([^<]+)</saml2?:$name>""").find(this).shouldNotBeNull().groupValues[1]

/** Where a browser stands after the SSO endpoint sent it on: the request ID and the flow. */
private class Started(
    val request: String,
    val flow: String,
) {
    val resume = "/saml/resume/$request"
}

class ResumeApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start()
        val sp = TestSp()
        val federation = application.getBean(FederationService::class.java)
        val member = with(environment) { application.user() }
        val outsider = with(environment) { application.user(OUTSIDER) }
        val spId =
            environment.acme.acting {
                federation.createIdentity(ACME)
                federation.registerServiceProvider("Wiki", sp.metadata().toByteArray(), Actor.System).also { id ->
                    federation.assign(id, listOf(member), Actor.System)
                }
            }

        afterSpec { application.close() }

        fun Browser.started(xml: String = authnRequest()): Started {
            val bounce = BOUNCE.find(get("/saml/sso?${sp.redirectQuery(xml, "state")}").body).shouldNotBeNull().groupValues[1]
            val proceeded = get(bounce)
            val flow = FLOW.find(proceeded.header("Location").shouldNotBeNull()).shouldNotBeNull().groupValues[1]
            return Started(bounce.substringAfterLast('/'), flow)
        }

        /** Walks the flow as the login page would and follows the URL it returns to. */
        fun Browser.signedIn(
            xml: String = authnRequest(),
            email: String = EMAIL,
        ): Reply {
            val started = started(xml)
            when (get("/api/flows/${started.flow}").json().text("step")) {
                "IDENTIFY" -> {
                    post("/api/flows/${started.flow}/login", loginBody(email))
                    post("/api/flows/${started.flow}/password", passwordBody(PASSWORD))
                }
                "PASSWORD" -> post("/api/flows/${started.flow}/password", passwordBody(PASSWORD))
            }
            val returnUrl = complete(started.flow).json().text("returnUrl")
            returnUrl shouldBe started.resume
            return get(returnUrl)
        }

        fun audit(action: String) = with(environment) { application.audit() }.filter { it.action == action }

        /** The page of a failed login says no reason, and its reference leads the admin to the record that does. */
        fun Reply.failedWith(
            reason: String,
            service: UUID? = null,
        ) {
            val (reference) = leadsTo(FAILED)
            val record = audit("sp.login_failed").single { it.reference == reference }
            record.actor shouldBe Actor.User(member)
            record.target shouldBe AuditTarget.user(member)
            record.ip.shouldNotBeNull()
            record.details shouldBe listOfNotNull(service?.let { "sp_id" to "$it" }, "reason" to reason).toMap()
        }

        context("an assigned user") {
            test("gets a signed Response at the checked ACS, under a policy that lets the form go there only") {
                val id = "_resume-${UUID.randomUUID()}"

                val reply = Browser(application).signedIn(authnRequest(id = id))

                reply.status shouldBe 200
                reply.header("Content-Type") shouldBe "text/html;charset=UTF-8"
                reply.header("Cache-Control") shouldBe "no-store"
                reply.header("Content-Security-Policy").shouldNotBeNull() shouldContain "form-action $SP_ACS;"
                reply.body shouldContain """action="$SP_ACS""""
                reply.body shouldContain """name="RelayState" value="state""""
                val response = reply.samlResponse()
                response shouldContain SUCCESS
                response.attribute("InResponseTo") shouldBe id
                response.attribute("Recipient") shouldBe SP_ACS
                response.element("Audience") shouldBe SP_ENTITY_ID
                response shouldContain "urn:oasis:names:tc:SAML:2.0:nameid-format:persistent"
                response shouldNotContain EMAIL
            }

            test("leaves a login in the journal") {
                val before = audit("sp.login").size

                Browser(application).signedIn()

                val entry = audit("sp.login").first()
                audit("sp.login").size shouldBe before + 1
                entry.actor shouldBe Actor.User(member)
                entry.target shouldBe AuditTarget.user(member)
                entry.details shouldBe mapOf("sp_id" to spId.toString())
            }

            test("gets in on FREE too, also into a service the tenant connected itself while it was on HUB") {
                environment.entitle(environment.acme, Plan.FREE)
                val downgraded = environment.start("--idp.tenants.cache-ttl=0s")
                try {
                    Browser(downgraded).signedIn().samlResponse() shouldContain SUCCESS
                } finally {
                    downgraded.close()
                    environment.entitle(environment.acme, Plan.HUB)
                }
            }

            test("gets the class and the time of the login it made") {
                val browser = Browser(application)

                val response = browser.signedIn().samlResponse()

                response.element("AuthnContextClassRef") shouldBe PPT
                val loggedInAt =
                    environment.sql
                        .queryForObject(
                            "SELECT max(authenticated_at) FROM ${environment.acme.table("sso_sessions")} WHERE user_id = ?",
                            Timestamp::class.java,
                            member,
                        )!!
                        .toInstant()
                Instant.parse(response.attribute("AuthnInstant")).truncatedTo(ChronoUnit.SECONDS) shouldBe
                    loggedInAt.truncatedTo(ChronoUnit.SECONDS)
                response.attribute("SessionNotOnOrAfter").let(Instant::parse).isAfter(loggedInAt) shouldBe true
            }
        }

        context("a product") {
            val productId = UUID.randomUUID()
            val entityId = "https://product.example/saml"
            val acs = "https://product.example/acs"

            /** What `worker` does when the catalog changes. */
            fun catalog(
                acsUrl: String = acs,
                running: Boolean = true,
            ) = environment.acme.acting {
                val product =
                    ProductSp(productId, entityId, "Product", acsUrl, emptyList(), authnRequestsSigned = false, SpSettings(), running)
                federation.syncProducts({ listOf(product) }) { _, _ -> }
                federation.serviceProviderByEntityId(entityId).shouldNotBeNull().also {
                    federation.assign(it.id, listOf(member), Actor.System)
                }
            }

            fun request(acsUrl: String = acs) = authnRequest(issuer = entityId, acsUrl = acsUrl)

            /** A login that is complete but for the way back to the product. */
            fun Browser.almostSignedIn(): Started =
                started(request()).also { started ->
                    post("/api/flows/${started.flow}/login", loginBody(EMAIL))
                    post("/api/flows/${started.flow}/password", passwordBody(PASSWORD))
                    complete(started.flow)
                }

            test("signs its users in like any SP") {
                catalog()

                Browser(application).signedIn(request()).body shouldContain """action="$acs""""
            }

            test("that is stopped takes no request and names no reason") {
                catalog(running = false)

                val refused = Browser(application).get("/saml/sso?${sp.redirectQuery(request())}")

                refused.leadsTo(FAILED)
            }

            test("that is stopped during a login gets no Response") {
                catalog()
                val browser = Browser(application)
                val started = browser.almostSignedIn()
                val denied = audit("sp.login_denied").size
                catalog(running = false)

                val reply = browser.get(started.resume)

                reply.leadsTo(NO_ACCESS)
                audit("sp.login_denied").size shouldBe denied + 1
            }

            test("whose address is corrected during a login sends nothing to the old one") {
                val product = catalog().id
                val browser = Browser(application)
                val started = browser.almostSignedIn()
                val moved = "https://product.example/v2/acs"
                catalog(moved)

                val reply = browser.get(started.resume)

                reply.failedWith("sp_changed", product)
                browser.signedIn(request(moved)).body shouldContain """action="$moved""""
            }
        }

        context("the way back") {
            test("spends the request once") {
                val browser = Browser(application)
                val started = browser.started()
                browser.post("/api/flows/${started.flow}/login", loginBody(EMAIL))
                browser.post("/api/flows/${started.flow}/password", passwordBody(PASSWORD))
                browser.complete(started.flow)
                browser.get(started.resume).status shouldBe 200

                browser.get(started.resume).failedWith("no_request")
            }

            test("in another browser gets nothing and leaves the request to its own browser") {
                val browser = Browser(application)
                val started = browser.started()
                browser.post("/api/flows/${started.flow}/login", loginBody(EMAIL))
                browser.post("/api/flows/${started.flow}/password", passwordBody(PASSWORD))
                browser.complete(started.flow)

                Browser(application).loggedIn().get(started.resume).leadsTo(FAILED)

                browser.get(started.resume).status shouldBe 200
            }

            test("without a session tells an anonymous visitor nothing about assignments, and keeps the request") {
                val assigned = Browser(application)
                val forMember = assigned.started()
                val recorded = audit("sp.login_failed").size

                assigned.get(forMember.resume).leadsTo(FAILED)

                audit("sp.login_failed").size shouldBe recorded
                assigned.post("/api/flows/${forMember.flow}/login", loginBody(EMAIL))
                assigned.post("/api/flows/${forMember.flow}/password", passwordBody(PASSWORD))
                assigned.complete(forMember.flow)
                assigned.get(forMember.resume).status shouldBe 200
            }

            test("does not let an old session past ForceAuthn") {
                val browser = Browser(application).loggedIn()
                val started = browser.started(authnRequest(forceAuthn = true))

                browser.get(started.resume).failedWith("demands_not_met", spId)
            }

            test("does not let a session of one factor past a demand for more") {
                val browser = Browser(application).loggedIn()
                val started = browser.started(authnRequest(requestedContext = requestedContext(REFEDS_MFA)))

                browser.get(started.resume).failedWith("demands_not_met", spId)
            }
        }

        context("a user who is not assigned") {
            test("gets the page for that after the login, and the journal records the refusal under the reference of the page") {
                val browser = Browser(application)

                val (service, reference, at) = browser.signedIn(email = OUTSIDER).leadsTo(NO_ACCESS)

                service shouldBe spId.toString()
                val denial = audit("sp.login_denied").first()
                denial.actor shouldBe Actor.User(outsider)
                denial.details shouldBe mapOf("sp_id" to spId.toString())
                denial.reference shouldBe reference
                Duration.between(Instant.ofEpochSecond(at.toLong()), Instant.now()).abs() shouldBeLessThan Duration.ofMinutes(5)
                val said = browser.get("/api/refused-logins/$service")
                said.status shouldBe 200
                said.json().text("application") shouldBe "Wiki"
                said.json().text("applicationUrl") shouldBe URI(SP_ACS).resolve("/").toString()
                said.json().text("login") shouldBe OUTSIDER
            }

            test("reads that only with a session, and not about a service the tenant does not have") {
                Browser(application).get("/api/refused-logins/$spId").status shouldBe 401
                Browser(application).loggedIn(OUTSIDER).get("/api/refused-logins/${UUID.randomUUID()}").status shouldBe 404
            }

            test("with IsPassive gets RequestDenied at the checked ACS") {
                val browser = Browser(application).loggedIn(OUTSIDER)

                val reply = browser.signedIn(authnRequest(isPassive = true), OUTSIDER)

                reply.status shouldBe 200
                reply.samlResponse() shouldContain REQUEST_DENIED
                reply.samlResponse() shouldNotContain "Assertion"
            }
        }

        context("a user without an email") {
            val username = "floor-0042"
            val entityId = "https://mailing.example/saml"
            val worker = with(environment) { application.user(email = null, username = username) }

            /** An SP that knows its users as [settings] say, and lets this one in. */
            fun service(settings: SpSettings): UUID =
                environment.acme.acting {
                    val id =
                        federation.serviceProviderByEntityId(entityId)?.id
                            ?: federation.registerServiceProvider("Mailing", TestSp(entityId).metadata().toByteArray(), Actor.System)
                    federation.changeSettings(id, settings, Actor.System)
                    federation.assign(id, listOf(worker), Actor.System)
                    id
                }

            test("learns that the service needs one, and the journal holds the reason under the reference of the page") {
                val id = service(SpSettings(nameIdFormat = NameIdFormat.EMAIL))
                val before = audit("sp.login").size
                val browser = Browser(application)

                val (service, reference) = browser.signedIn(authnRequest(issuer = entityId), username).leadsTo(NEEDS_EMAIL)

                service shouldBe "$id"
                val denial = audit("sp.login_denied").first()
                denial.actor shouldBe Actor.User(worker)
                denial.details shouldBe mapOf("sp_id" to "$id", "reason" to "email_missing")
                denial.reference shouldBe reference
                audit("sp.login").size shouldBe before
                browser.get("/api/refused-logins/$service").json().text("login") shouldBe username
            }

            test("with IsPassive gets RequestDenied at the checked ACS") {
                val id = service(SpSettings(nameIdFormat = NameIdFormat.EMAIL))
                val browser = Browser(application).loggedIn(username)

                val reply = browser.signedIn(authnRequest(issuer = entityId, isPassive = true), username)

                reply.status shouldBe 200
                reply.body shouldContain """action="$SP_ACS""""
                reply.samlResponse() shouldContain REQUEST_DENIED
                reply.samlResponse() shouldNotContain "Assertion"
                audit("sp.login_denied").first().details shouldBe mapOf("sp_id" to "$id", "reason" to "email_missing")
            }

            test("gets in where the service only asks for the address as an attribute, which is left out") {
                service(SpSettings(attributes = setOf(SamlAttribute.EMAIL, SamlAttribute.DISPLAY_NAME)))

                val response = Browser(application).signedIn(authnRequest(issuer = entityId), username).samlResponse()

                response shouldContain SUCCESS
                response shouldNotContain SamlAttribute.EMAIL.oid
            }

            test("is told nothing of an address by a service they are not assigned to") {
                val id = service(SpSettings(nameIdFormat = NameIdFormat.EMAIL))
                environment.acme.acting { federation.unassign(id, listOf(worker), Actor.System) }

                Browser(application).signedIn(authnRequest(issuer = entityId), username).leadsTo(NO_ACCESS)
            }
        }

        context("a live session") {
            test("does not get past the assignment, and a withdrawn one counts at the next login") {
                val browser = Browser(application).loggedIn()
                browser.signedIn().status shouldBe 200
                environment.acme.acting { federation.unassign(spId, listOf(member), Actor.System) }

                try {
                    browser.signedIn().leadsTo(NO_ACCESS)
                } finally {
                    environment.acme.acting { federation.assign(spId, listOf(member), Actor.System) }
                }
            }
        }
    })
