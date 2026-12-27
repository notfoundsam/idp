package idp.ops

import idp.sharedkernel.scheduling.ScheduledOutcome
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import tools.jackson.databind.JsonNode
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID

private const val CHANGES = "/api/catalog-changes"
private const val PRODUCTS = "/api/products"

/** A new P-256 public key as PEM, escaped for a JSON string. */
fun catalogKey(): String {
    val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    return "-----BEGIN PUBLIC KEY-----\\n${Base64.getEncoder().encodeToString(key.public.encoded)}\\n-----END PUBLIC KEY-----"
}

fun catalogSettings(
    name: String,
    acsUrl: String = "https://wiki.example/acs",
): String =
    """
    {"name":"$name","acsUrl":"$acsUrl","signingCertificates":[],"authnRequestsSigned":false,"attributes":["EMAIL"],
     "signedPart":"ASSERTION","signatureAlgorithm":"RSA_PSS_SHA256"}
    """.trimIndent()

fun catalogRegistration(name: String): String =
    """
    {"kind":"REGISTER","entityId":"https://${name.lowercase()}.example/saml","settings":${catalogSettings(
        name,
    )},"publicKey":"${catalogKey()}"}
    """.trimIndent()

class CatalogOpsApiTest :
    FunSpec({
        val environment = OpsEnvironment()
        val application = environment.start()
        val port = application.environment.getProperty("local.server.port")
        val author = environment.signedIn(port, displayName = "Alice")
        val approver = environment.signedIn(port, displayName = "Bob")
        val bystander = environment.signedIn(port, approver = false)

        afterSpec { application.close() }

        beforeTest { environment.sql.update("DELETE FROM platform.operator_audit") }

        fun submitted(body: String): String =
            author
                .post(CHANGES, body)
                .also { it.status shouldBe 201 }
                .json()
                .get("id")
                .asString()

        fun change(id: String): JsonNode = author.get("$CHANGES/$id").json()

        fun product(name: String): JsonNode? =
            author
                .get(PRODUCTS)
                .json()
                .get("products")
                .firstOrNull { it.get("settings").get("name").asString() == name }

        fun apply(id: String) = environment.applyDueCatalogChange(UUID.fromString(id))

        fun registered(name: String): JsonNode {
            val id = submitted(catalogRegistration(name))
            approver.post("$CHANGES/$id/approve").status shouldBe 204
            apply(id) shouldBe ScheduledOutcome.APPLIED
            return product(name)!!
        }

        fun actions(): List<String> =
            environment.audit().sortedBy { it["occurred_at"].toString() }.map { it["action"].toString() }.filter {
                it.startsWith(
                    "catalog",
                )
            }

        test("a product is registered by two operators and a delay, with every name and value to see") {
            val id = submitted(catalogRegistration("Wiki"))

            change(id).run {
                get("authorName").asString() shouldBe "Alice"
                get("status").asString() shouldBe "PENDING"
                get("from").isNull shouldBe true
                get("to").get("acsUrl").asString() shouldBe "https://wiki.example/acs"
                get("requiredApprovals").asInt() shouldBe 1
            }
            author.post("$CHANGES/$id/approve").status shouldBe 422
            bystander.post("$CHANGES/$id/approve").run {
                status shouldBe 403
                json().get("error").asString() shouldBe "approver_required"
            }
            approver.post("$CHANGES/$id/approve").status shouldBe 204
            product("Wiki").shouldBeNull()
            change(id).run {
                get("status").asString() shouldBe "SCHEDULED"
                get("approvals").single().get("operatorName").asString() shouldBe "Bob"
            }

            apply(id) shouldBe ScheduledOutcome.APPLIED

            product("Wiki")!!
                .get("keys")
                .single()
                .get("kid")
                .asString() shouldBe change(id).get("kid").asString()
            environment.audit().filter { it["action"] == "catalog_change.applied" }.map { it["actor"] } shouldContainExactly
                listOf(approver.operator.toString())
        }

        test("a correction shows from and to, and any operator stops it before its time, with the reason out of the journal") {
            val wiki = registered("Corrected").get("id").asString()
            val moved = catalogSettings("Corrected", "https://evil.example/acs")
            val id = submitted("""{"kind":"UPDATE","productId":"$wiki","settings":$moved}""")
            change(id).run {
                get("from").get("acsUrl").asString() shouldBe "https://wiki.example/acs"
                get("to").get("acsUrl").asString() shouldBe "https://evil.example/acs"
            }
            approver.post("$CHANGES/$id/approve").status shouldBe 204

            bystander.post("$CHANGES/$id/veto", """{"reason":"not our address"}""").status shouldBe 204

            change(id).get("vetoReason").asString() shouldBe "not our address"
            environment.audit().joinToString { it["details"].toString() } shouldNotContain "not our address"
            product("Corrected")!!.get("settings").get("acsUrl").asString() shouldBe "https://wiki.example/acs"
        }

        test("one operator who is no approver stops a product and revokes its key at once") {
            val product = registered("Stopped")
            val id = product.get("id").asString()
            val kid =
                product
                    .get("keys")
                    .single()
                    .get("kid")
                    .asString()

            bystander.post("$PRODUCTS/$id/suspend").status shouldBe 204
            bystander.delete("$PRODUCTS/$id/keys/$kid").status shouldBe 204

            product("Stopped")!!.run {
                get("suspendedAt").isNull shouldBe false
                get("keys").values().shouldBeEmpty()
            }
            actions().takeLast(2) shouldContainExactly listOf("catalog.product_suspended", "catalog.product_key_revoked")

            val resume = submitted("""{"kind":"UPDATE","productId":"$id","settings":${catalogSettings("Stopped")},"resume":true}""")
            approver.post("$CHANGES/$resume/approve").status shouldBe 204
            apply(resume) shouldBe ScheduledOutcome.APPLIED
            product("Stopped")!!.get("suspendedAt").isNull shouldBe true
        }

        test("an approval of an operator who left counts no more, so the change fails at its time") {
            val leaving = environment.signedIn(port)
            val id = submitted(catalogRegistration("Orphan"))
            leaving.post("$CHANGES/$id/approve").status shouldBe 204
            environment.reenrol(leaving.operator)

            change(id).get("approvals").values().shouldBeEmpty()
            apply(id) shouldBe ScheduledOutcome.FAILED

            change(id).get("failure").asString() shouldBe "Change $id holds 0 of the 1 approvals it needs"
            product("Orphan").shouldBeNull()
        }

        test("a setting left out, an unknown one and an invalid one are refused") {
            val settings = catalogSettings("Refused")

            fun refused(
                body: String,
                status: Int,
            ) = author.post(CHANGES, """{"kind":"REGISTER","entityId":"https://refused.example","settings":$body}""").status shouldBe status

            refused(settings.replace(""""authnRequestsSigned":false,""", ""), 400)
            refused(settings.replace("ASSERTION", "NONE"), 400)
            refused(settings.replace("https://wiki", "http://wiki"), 422)
            refused(settings.replace("\"signingCertificates\":[]", "\"signingCertificates\":[\"AAAA\"]"), 422)
            product("Refused").shouldBeNull()
        }

        test("nobody without a session reaches the catalog") {
            OpsClient(port).run {
                get(PRODUCTS).status shouldBe 401
                get(CHANGES).status shouldBe 401
            }
        }
    })
