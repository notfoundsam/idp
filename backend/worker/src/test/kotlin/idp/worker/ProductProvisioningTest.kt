package idp.worker

import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import com.nimbusds.jose.util.Base64URL
import com.nimbusds.jwt.SignedJWT
import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.outbound.application.OutboundService
import idp.outbound.application.ProductServices
import idp.outbound.testing.FakeScimServer
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.SigningKeys
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.TenantContext
import idp.tenancy.application.TenancyService
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.boot.runApplication
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private val ADMIN = Actor.User(UUID.randomUUID())
private const val ADA = "ada@acme.test"

/** Our own products as the whole `worker` serves them: the address from the catalog, the token from the key of the IdP. */
class ProductProvisioningTest :
    FunSpec({
        val environment = WorkerEnvironment()
        val context = runApplication<WorkerApplication>(*environment.arguments, "--EGRESS_ALLOW_LOCAL=true")
        val federation = context.getBean(FederationService::class.java)
        val outbound = context.getBean(OutboundService::class.java)
        val identity = context.getBean(IdentityService::class.java)
        val tenancy = context.getBean(TenancyService::class.java)
        val services = context.getBean(ProductServices::class.java)
        val published =
            context
                .getBean(SigningKeys::class.java)
                .published()
                .single()
        val key = ECKey.Builder(Curve.P_256, Base64URL(published.x), Base64URL(published.y)).keyID(published.kid).build()

        afterSpec { context.close() }

        fun <T> TenantContext.acting(block: () -> T): T = TenantContext.with(this, block)

        fun tenant(host: String): TenantContext {
            val id = environment.database.tenantSchema()
            val kek = environment.kms.createKey("tenant-${UUID.randomUUID()}")
            environment.jdbc.update(
                "INSERT INTO platform.tenants (id, name, status, plan, kek_uri) VALUES (?, 'Acme', 'ACTIVE', 'HUB', ?)",
                id,
                kek,
            )
            environment.jdbc.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", host, id)
            return TenantContext(id, kek).also { it.acting { context.getBean(KeyHierarchy::class.java).createTenantKey() } }
        }

        fun product(scimUrl: String?): UUID {
            val id = UUID.randomUUID()
            environment.jdbc.update(
                """
                INSERT INTO platform.catalog_products (id, name, entity_id, acs_url, signing_certificates, authn_requests_signed,
                    released_attributes, signed_part, signature_algorithm, scim_url, created_at)
                VALUES (?, ?, ?, 'https://wiki.test/acs', '{}', false, '{}', 'ASSERTION', 'RSA_PSS_SHA256', ?, now())
                """,
                id,
                "Wiki $id",
                "https://$id.test",
                scimUrl,
            )
            return id
        }

        /** Changed as an applied change or a suspension leaves it, with the event it publishes. */
        fun change(
            product: UUID,
            set: String,
        ) {
            environment.jdbc.update("UPDATE platform.catalog_products SET $set WHERE id = ?", product)
            tenancy.announceProduct(product)
        }

        suspend fun TenantContext.holding(product: UUID): UUID {
            environment.jdbc.update("INSERT INTO platform.tenant_products (tenant_id, product_id) VALUES (?, ?)", tenantId, product)
            tenancy.announceProduct(product)
            return eventually(20.seconds) { acting { federation.runningProduct(product) }.shouldNotBeNull() }
        }

        fun TenantContext.admitted(
            sp: UUID,
            email: String = ADA,
        ): UUID = acting { identity.invite(email, UserRole.USER, ADMIN).also { federation.assign(sp, listOf(it), ADMIN) } }

        /** Every event but the invitations, which no mail server takes here. */
        suspend fun handled() =
            eventually(20.seconds) {
                environment.jdbc.queryForObject(
                    "SELECT count(*) FROM platform.outbox WHERE status <> 'DONE' AND event_type <> 'user.invited'",
                    Int::class.java,
                ) shouldBe 0
            }

        fun FakeScimServer.active() = accounts().filterValues { it.path("active").asBoolean() }.keys

        test("each tenant that turns a product on calls it with a token of its own, which the published key verifies") {
            FakeScimServer().use { server ->
                server.accepts = { SignedJWT.parse(it).verify(ECDSAVerifier(key)) }
                val product = product(server.url)
                val hosts = listOf("acme.idp.test", "globex.idp.test")
                hosts.forEachIndexed { i, host ->
                    val tenant = tenant(host)
                    val sp = tenant.holding(product)
                    tenant.admitted(sp, "user$i@acme.test")
                    tenant.acting { outbound.enable(sp, ADMIN) }
                }

                eventually(20.seconds) { server.active() shouldBe setOf("user0@acme.test", "user1@acme.test") }

                val tokens = server.calls.map { SignedJWT.parse(it.token) }.shouldNotBeEmpty()
                tokens.map { it.jwtClaimsSet.issuer }.toSet() shouldBe hosts.map { "https://$it" }.toSet()
                tokens.forEach {
                    it.header.keyID shouldBe key.computeThumbprint().toString()
                    it.jwtClaimsSet.audience shouldBe listOf(server.url)
                    it.jwtClaimsSet.claims.keys shouldBe setOf("iss", "aud", "iat", "exp")
                    it.jwtClaimsSet.expirationTime.time - it.jwtClaimsSet.issueTime.time shouldBe 300_000
                }
            }
        }

        test("another address reaches every tenant by itself, and a stopped product is called again once it runs") {
            FakeScimServer().use { old ->
                FakeScimServer().use { new ->
                    listOf(old, new).forEach { server -> server.accepts = { true } }
                    val product = product(old.url)
                    val tenant = tenant("moving.idp.test")
                    val sp = tenant.holding(product)
                    val ada = tenant.admitted(sp)
                    tenant.acting { outbound.enable(sp, ADMIN) }
                    eventually(20.seconds) { old.active() shouldBe setOf(ADA) }

                    change(product, "scim_url = '${new.url}'")
                    eventually(20.seconds) { new.active() shouldBe setOf(ADA) }

                    change(product, "suspended_at = now()")
                    eventually(20.seconds) { tenant.acting { federation.runningProduct(product) }.shouldBeNull() }
                    handled()
                    new.calls.clear()
                    tenant.acting { federation.unassign(sp, listOf(ada), ADMIN) }
                    handled()
                    new.calls.size shouldBe 0

                    change(product, "suspended_at = NULL")
                    eventually(20.seconds) { new.active() shouldBe emptySet() }
                    new.accounts().keys shouldBe setOf(ADA)
                }
            }
        }

        test("only a running product with an address that the tenant holds is served, whatever the events say so far") {
            val tenant = tenant("strict.idp.test")
            val product = product("https://wiki.test/scim")
            val silent = product(null)

            fun served(id: UUID) = tenant.acting { services.of(id) }?.url
            served(product).shouldBeNull()
            listOf(product, silent).forEach { tenant.holding(it) }

            served(product) shouldBe "https://wiki.test/scim"
            served(silent).shouldBeNull()
            served(UUID.randomUUID()).shouldBeNull()
            environment.jdbc.update("UPDATE platform.catalog_products SET suspended_at = now() WHERE id = ?", product)
            served(product).shouldBeNull()
            environment.jdbc.update("UPDATE platform.catalog_products SET suspended_at = NULL WHERE id = ?", product)
            environment.jdbc.update("DELETE FROM platform.tenant_products WHERE product_id = ?", product)
            served(product).shouldBeNull()
        }
    })
