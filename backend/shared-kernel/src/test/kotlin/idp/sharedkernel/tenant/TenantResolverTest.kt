package idp.sharedkernel.tenant

import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.migration.update
import idp.sharedkernel.testing.TestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private class ManualTicker : Ticker {
    private val nanos = AtomicLong()

    override fun read(): Long = nanos.get()

    fun advance(duration: Duration) {
        nanos.addAndGet(duration.toNanos())
    }
}

private class Platform {
    val database = TestDatabase.migrated()
    val owner = database.owner()
    val ticker = ManualTicker()
    val ttl: Duration = Duration.ofSeconds(30)
    val resolver = TenantResolver(PlatformTransaction(database.role("app_runtime")), ttl, ticker)

    fun tenant(
        host: String,
        status: String = "ACTIVE",
        kekUri: String? = null,
        plan: String = "FREE",
    ): UUID {
        val id = UUID.randomUUID()
        val kek = kekUri?.let { "'$it'" } ?: "NULL"
        owner.update(
            "INSERT INTO platform.tenants (id, name, status, kek_uri, plan) VALUES ('$id', 'tenant', '$status', $kek, '$plan')",
        )
        owner.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES ('$host', '$id')")
        return id
    }

    fun grant(
        tenant: UUID,
        feature: String,
    ) {
        owner.update("INSERT INTO platform.tenant_feature_grants (tenant_id, feature) VALUES ('$tenant', '$feature')")
    }

    fun override(
        tenant: UUID,
        limit: String,
        value: Long,
    ) {
        owner.update("INSERT INTO platform.tenant_limit_overrides (tenant_id, limit_name, value) VALUES ('$tenant', '$limit', $value)")
    }
}

class TenantResolverTest :
    FunSpec({
        test("a host resolves to its tenant with the KEK URI") {
            Platform().run {
                val id = tenant("acme.idp.test", kekUri = "hcvault://transit/acme")

                resolver.resolve("acme.idp.test") shouldBe
                    ResolvedTenant(id, TenantStatus.ACTIVE, "hcvault://transit/acme", "tenant", Entitlements(Plan.FREE))
            }
        }

        test("the tenant comes with its plan, grants and overrides") {
            Platform().run {
                val id = tenant("acme.idp.test", plan = "FREE")
                grant(id, "GROUPS")
                override(id, "MAX_USERS", 250)
                val other = tenant("globex.idp.test", plan = "HUB")

                resolver.resolve("acme.idp.test")?.entitlements shouldBe
                    Entitlements(Plan.FREE, setOf(Feature.GROUPS), mapOf(Limit.MAX_USERS to 250L))
                resolver.resolve("globex.idp.test")?.entitlements shouldBe Entitlements(Plan.HUB)
                resolver.resolve("globex.idp.test")?.id shouldBe other
            }
        }

        test("names the release does not know are ignored") {
            Platform().run {
                val id = tenant("acme.idp.test", plan = "ENTERPRISE")
                grant(id, "TELEPATHY")
                grant(id, "GROUPS")
                override(id, "MAX_PLANETS", 3)

                resolver.resolve("acme.idp.test")?.entitlements shouldBe Entitlements(Plan.FREE, setOf(Feature.GROUPS))
            }
        }

        test("a plan change takes effect within the TTL") {
            Platform().run {
                val id = tenant("acme.idp.test")
                resolver.resolve("acme.idp.test")?.entitlements shouldBe Entitlements(Plan.FREE)

                owner.update("UPDATE platform.tenants SET plan = 'HUB' WHERE id = '$id'")
                grant(id, "GROUPS")

                ticker.advance(ttl.minusSeconds(1))
                resolver.resolve("acme.idp.test")?.entitlements shouldBe Entitlements(Plan.FREE)

                ticker.advance(Duration.ofSeconds(1))
                resolver.resolve("acme.idp.test")?.entitlements shouldBe Entitlements(Plan.HUB, setOf(Feature.GROUPS))
            }
        }

        test("an unknown host resolves to nothing") {
            Platform().run {
                resolver.resolve("nobody.idp.test").shouldBeNull()
            }
        }

        test("hosts are case-insensitive") {
            Platform().run {
                val id = tenant("acme.idp.test")

                resolver.resolve("ACME.idp.TEST")?.id shouldBe id
            }
        }

        test("a host longer than DNS allows is not looked up") {
            Platform().run {
                val host = "a".repeat(254)
                tenant(host)

                resolver.resolve(host).shouldBeNull()
            }
        }

        test("a status change takes effect within the TTL") {
            Platform().run {
                val id = tenant("acme.idp.test")
                resolver.resolve("acme.idp.test")?.status shouldBe TenantStatus.ACTIVE

                owner.update("UPDATE platform.tenants SET status = 'SUSPENDED' WHERE id = '$id'")

                ticker.advance(ttl.minusSeconds(1))
                resolver.resolve("acme.idp.test")?.status shouldBe TenantStatus.ACTIVE

                ticker.advance(Duration.ofSeconds(1))
                resolver.resolve("acme.idp.test")?.status shouldBe TenantStatus.SUSPENDED
            }
        }

        test("a new tenant appears within the TTL even after a miss") {
            Platform().run {
                resolver.resolve("acme.idp.test").shouldBeNull()
                val id = tenant("acme.idp.test")

                resolver.resolve("acme.idp.test").shouldBeNull()

                ticker.advance(ttl)
                resolver.resolve("acme.idp.test")?.id shouldBe id
            }
        }
    })
