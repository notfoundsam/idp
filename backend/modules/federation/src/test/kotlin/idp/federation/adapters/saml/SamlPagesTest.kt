package idp.federation.adapters.saml

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import java.util.UUID

private const val HOSTILE = "\"><script>alert(1)</script><a href='x"

class SamlPagesTest :
    FunSpec({
        context("the form to the ACS") {
            test("escapes the RelayState, so it stays a value") {
                val page = SamlPages.post("https://sp.example/acs", "UkVTUE9OU0U=", HOSTILE)

                page.html shouldNotContain "<script>alert"
                page.html shouldContain "value=\"&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;&lt;a href=&#39;x\""
            }

            test("leaves the RelayState out when the SP sent none") {
                SamlPages.post("https://sp.example/acs", "UkVTUE9OU0U=", null).html shouldNotContain "RelayState"
            }

            test("runs only its own script and posts only to the ACS") {
                val page = SamlPages.post("https://sp.example/saml/acs?x=1", "UkVTUE9OU0U=", null)
                val csp = page.csp.shouldNotBeNull()
                val nonce = Regex("'nonce-([^']+)'").find(csp)!!.groupValues[1]

                csp shouldContain "default-src 'none'"
                csp shouldContain "form-action https://sp.example/saml/acs;"
                csp shouldContain "frame-ancestors 'none'"
                page.html shouldContain "<script nonce=\"$nonce\">"
                page.html shouldContain "action=\"https://sp.example/saml/acs?x=1\""
            }

            test("draws a new nonce each time") {
                SamlPages.post("https://sp.example/acs", "A", null).csp shouldNotBe SamlPages.post("https://sp.example/acs", "A", null).csp
            }

            test("cannot widen its policy through the ACS URL") {
                val csp = SamlPages.post("https://sp.example/a;script-src,b", "A", null).csp.shouldNotBeNull()

                csp shouldContain "form-action https://sp.example/a%3Bscript-src%2Cb;"
                csp
                    .split(';')
                    .map { it.trim() }
                    .filter { it.startsWith("script-src") }
                    .size shouldBe 1
            }

            test("keeps a port of the ACS") {
                SamlPages.post("https://sp.example:8443/acs", "A", null).csp.shouldNotBeNull() shouldContain
                    "form-action https://sp.example:8443/acs;"
            }
        }

        context("the way back to this origin") {
            test("needs no script and keeps the closed policy") {
                val page = SamlPages.bounce("/saml/sso/1234")

                page.csp.shouldBeNull()
                page.html shouldContain "<meta http-equiv=\"refresh\" content=\"0;url=/saml/sso/1234\">"
                page.html shouldNotContain "<script"
                page.html shouldContain "<noscript><p><a href=\"/saml/sso/1234\">"
            }
        }

        context("a login that ends without a Response") {
            test("leads to a page of the login app that names the reference alone") {
                val page = SamlPages.failed("K7QM-3XRD")

                page.status shouldBe 303
                page.html shouldBe ""
                page.location shouldBe "/login/failed?reference=K7QM-3XRD"
            }

            test("for lack of access names the service by its ID and the time") {
                val id = UUID.fromString("3f1c9a52-6b0d-4e8a-9c47-1d2e5f8a7b36")

                SamlPages.denied(id, "K7QM-3XRD", Instant.ofEpochSecond(1_800_000_000)).location shouldBe
                    "/login/no-access?application=$id&reference=K7QM-3XRD&at=1800000000"
            }

            test("gets a reference of its own that nobody misreads") {
                val references = List(500) { LoginReference.next() }

                references.toSet() shouldHaveSize references.size
                references.forEach { it shouldMatch Regex("[2-9A-HJKMNP-TV-Z]{4}-[2-9A-HJKMNP-TV-Z]{4}") }
            }
        }
    })
