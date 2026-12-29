package idp.worker.seed

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenantCreation
import idp.worker.WorkerEnvironment
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID

private val AUTHOR = Actor.Operator("alice")
private val ALL: (String, Instant) -> Boolean = { _, _ -> true }

private fun publicKey(): String {
    val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    return Base64.getEncoder().encodeToString(pair.public.encoded)
}

class LocalProductsTest :
    FunSpec({
        val environment = WorkerEnvironment()
        val jdbc = environment.jdbc
        val ops = environment.operatorService()
        val local = arrayOf("--spring.profiles.active=local", "--EGRESS_ALLOW_LOCAL=true")

        class Run(
            val code: Int,
            val out: String,
            val err: String,
        )

        fun run(vararg arguments: String): Run {
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val code = runLocalProduct(*environment.arguments, *arguments, out = PrintStream(out), err = PrintStream(err))
            return Run(code, out.toString().trim(), err.toString().trim())
        }

        fun activeTenant(entitlements: Entitlements = Entitlements(Plan.FREE)): UUID {
            val request =
                ops.submitCreation(
                    TenantCreation("Acme", null, null, "ada@acme.example", entitlements),
                    AUTHOR,
                    RequestChannel.API,
                )
            ops.approveRequest(request, Actor.Operator("bob"), 1, counts = ALL)
            val tenant = jdbc.queryForObject("SELECT tenant_id FROM platform.tenant_requests WHERE id = ?", UUID::class.java, request)!!
            jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
            return tenant
        }

        fun held(tenant: UUID): Set<String> =
            jdbc
                .queryForList(
                    "SELECT p.name FROM platform.tenant_products t JOIN platform.catalog_products p ON p.id = t.product_id " +
                        "WHERE t.tenant_id = ?",
                    String::class.java,
                    tenant,
                ).filterNotNull()
                .toSet()

        fun products(name: String) = jdbc.queryForList("SELECT * FROM platform.catalog_products WHERE name = ?", name)

        test("the host of a product is its name in lower case with hyphens") {
            mapOf("Time Clock" to "time-clock", "  R&D  Notes! " to "r-d-notes", "Wiki2" to "wiki2", "…" to "").forEach { (name, host) ->
                LocalProducts.hostOf(name) shouldBe host
            }
        }

        test("registers a product at its host and gives it to each tenant beside what the tenant has") {
            val entitlements = Entitlements(Plan.FREE, setOf(Feature.GROUPS), mapOf(Limit.MAX_USERS to 7))
            val (first, second) = activeTenant(entitlements) to activeTenant()
            run(*local, "Time Clock", publicKey(), "$first").code shouldBe 0

            val run = run(*local, "Team Wiki", publicKey(), "$first", "$second")

            run.err shouldBe ""
            run.code shouldBe 0
            products("Team Wiki").single().run {
                get("entity_id") shouldBe "https://team-wiki.idp.test/saml"
                get("acs_url") shouldBe "https://team-wiki.idp.test/acs"
                get("scim_url") shouldBe "http://scim:8080/team-wiki/scim/v2"
            }
            held(first) shouldBe setOf("Time Clock", "Team Wiki")
            held(second) shouldBe setOf("Team Wiki")
            ops.entitlements(first) shouldBe entitlements
        }

        test("a second run keeps the product and asks nothing for a tenant that holds it") {
            val tenant = activeTenant()
            run(*local, "Planner", publicKey(), "$tenant").code shouldBe 0
            val before = products("Planner")

            val run = run(*local, "Planner", publicKey(), "$tenant")

            run.code shouldBe 0
            run.out shouldContain "held already by $tenant"
            products("Planner").map { it["id"] to it["version"] } shouldBe before.map { it["id"] to it["version"] }
        }

        test("a tenant that may not change is named, and the others still get the product") {
            val suspended = activeTenant()
            jdbc.update("UPDATE platform.tenants SET status = 'OFFBOARDING', version = version + 1 WHERE id = ?", suspended)
            val tenant = activeTenant()

            val run = run(*local, "Survey", publicKey(), "$suspended", "$tenant")

            run.code shouldBe 1
            run.err shouldContain "refused for $suspended"
            held(tenant) shouldBe setOf("Survey")
        }

        test("a key that is none registers nothing") {
            val run = run(*local, "Keyless", "AAAA")

            run.code shouldBe 1
            run.err shouldBe "refused Keyless: InvalidProduct"
            products("Keyless") shouldBe emptyList()
        }

        mapOf(
            "no argument" to emptyList(),
            "no key" to listOf("Wiki"),
            "a name without a letter or a digit" to listOf("!", "AAAA"),
            "a tenant that is no id" to listOf("Wiki", "AAAA", "acme"),
        ).forEach { (name, arguments) ->
            test("with $name prints its usage and starts nothing") {
                val run = run(*local, *arguments.toTypedArray())

                run.code shouldBe 1
                run.err shouldBe "usage: local-product <name> <public-key> [<tenant-id>...]"
            }
        }

        listOf(emptyList(), listOf("--spring.profiles.active=prod"), listOf("--spring.profiles.active=local,staging")).forEach { settings ->
            test("refuses to run with ${settings.ifEmpty { listOf("no profile") }.single()} and registers nothing") {
                val run = run(*settings.toTypedArray(), "Elsewhere", publicKey())

                run.code shouldBe 2
                run.err shouldBe "refused: local-product runs only in the local profile"
                products("Elsewhere") shouldBe emptyList()
            }
        }
    })
