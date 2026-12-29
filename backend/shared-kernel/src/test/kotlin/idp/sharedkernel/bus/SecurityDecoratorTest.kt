package idp.sharedkernel.bus

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.bus.decorators.SecurityDecorator
import idp.sharedkernel.migration.update
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.FeatureRequiredException
import idp.sharedkernel.security.MayRequireFeatures
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.ReauthenticationRequiredException
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantResolver
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.web.ClientIp
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.reflect.KClass

private const val CLIENT_ADDRESS = "203.0.113.9"
private val MANAGE = Permission("manage")
private val ADMIN = Role("admin")
private val MEMBER = Role("member")
private val ACTOR = Actor.User(UUID.randomUUID())
private val TENANT: UUID = UUID.randomUUID()

@RequiresFeature(Feature.GROUPS)
private class CreateGroup : Command<String>

@RequiresFeature(Feature.CUSTOM_APPS)
private class RegisterApp :
    Command<String>,
    RequiresFreshAuthentication

private class BlockUser : Command<String>

@RequiresFeature(Feature.CONSOLE_USERS)
private class Invite(
    intoGroups: Boolean,
) : Command<String>,
    MayRequireFeatures {
    override val alsoRequired = if (intoGroups) setOf(Feature.GROUPS) else emptySet()
}

private object AdminConfig : SecurityConfig {
    override val permissions =
        mapOf<KClass<out Message<*>>, Permission?>(
            CreateGroup::class to MANAGE,
            RegisterApp::class to MANAGE,
            BlockUser::class to MANAGE,
            Invite::class to MANAGE,
        )
    override val roles = mapOf(ADMIN to setOf(MANAGE))
}

private class Journal : AuditLog {
    val records = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) = error("A denial never joins a transaction")

    override fun recordDenial(record: AuditRecord) {
        records += record
    }
}

class SecurityDecoratorTest :
    FunSpec({
        val clock = MovableClock()
        val audit = Journal()
        val decorator = SecurityDecorator(listOf(AdminConfig), audit, clock)
        val admin = Principal(ACTOR, ADMIN, clock.instant())

        beforeTest { audit.records.clear() }

        fun send(
            message: Message<String>,
            entitlements: Entitlements?,
            principal: Principal = admin,
        ) = SecurityContext.with(principal) {
            TenantContext.with(TenantContext(TENANT, null, entitlements)) {
                ClientIp.with(ClientIp(CLIENT_ADDRESS)) { decorator.around(message) { "done" } }
            }
        }

        test("a marked message passes when the plan holds the feature") {
            send(CreateGroup(), Entitlements(Plan.HUB)) shouldBe "done"

            audit.records.shouldBeEmpty()
        }

        test("a grant on top of the plan is enough") {
            send(CreateGroup(), Entitlements(Plan.FREE, grants = setOf(Feature.GROUPS))) shouldBe "done"
        }

        test("a marked message is refused without the feature, and the refusal is journaled") {
            val refusal = shouldThrow<FeatureRequiredException> { send(CreateGroup(), Entitlements(Plan.FREE)) }

            refusal.feature shouldBe Feature.GROUPS
            val record = audit.records.single()
            record.action shouldBe "access.feature_required"
            record.actor shouldBe ACTOR
            record.ip shouldBe CLIENT_ADDRESS
            record.details shouldBe mapOf("message" to CreateGroup::class.java.name, "feature" to "GROUPS")
        }

        test("a grant of another feature does not help") {
            shouldThrow<FeatureRequiredException> {
                send(CreateGroup(), Entitlements(Plan.FREE, grants = setOf(Feature.CUSTOM_APPS)))
            }
        }

        test("a message that carries more asks for more, and without it for its own feature alone") {
            val users = Entitlements(Plan.FREE, grants = setOf(Feature.CONSOLE_USERS))

            send(Invite(intoGroups = false), users) shouldBe "done"
            shouldThrow<FeatureRequiredException> { send(Invite(intoGroups = true), users) }.feature shouldBe Feature.GROUPS
            shouldThrow<FeatureRequiredException> { send(Invite(intoGroups = true), Entitlements(Plan.FREE)) }.feature shouldBe
                Feature.CONSOLE_USERS
            send(Invite(intoGroups = true), Entitlements(Plan.HUB)) shouldBe "done"

            audit.records.map { it.details["feature"] } shouldBe listOf("GROUPS", "CONSOLE_USERS")
        }

        test("an unmarked message passes on any plan and without entitlements") {
            send(BlockUser(), Entitlements(Plan.FREE)) shouldBe "done"
            send(BlockUser(), null) shouldBe "done"

            audit.records.shouldBeEmpty()
        }

        test("a caller without the role gets the role refusal, not the feature one") {
            shouldThrow<AccessDeniedException> {
                send(CreateGroup(), Entitlements(Plan.FREE), Principal(ACTOR, MEMBER, clock.instant()))
            }

            audit.records.single().action shouldBe "access.denied"
        }

        test("a stale login without the feature gets the feature refusal") {
            val stale = Principal(ACTOR, ADMIN, clock.instant().minus(Duration.ofHours(1)))

            shouldThrow<FeatureRequiredException> { send(RegisterApp(), Entitlements(Plan.FREE), stale) }
            shouldThrow<ReauthenticationRequiredException> { send(RegisterApp(), Entitlements(Plan.HUB), stale) }

            audit.records.map { it.action } shouldBe listOf("access.feature_required", "access.reauthentication_required")
        }

        test("without bound entitlements a marked message is refused") {
            shouldThrow<FeatureRequiredException> { send(CreateGroup(), null) }

            shouldThrow<FeatureRequiredException> {
                SecurityContext.with(admin) { decorator.around(CreateGroup()) { "done" } }
            }
            audit.records.map { it.action } shouldBe List(2) { "access.feature_required" }
        }

        test("a plan change reaches the check once the tenant cache expires") {
            val database = TestDatabase.migrated()
            val owner = database.owner()
            val nanos = AtomicLong()
            val ttl = Duration.ofSeconds(30)
            val resolver = TenantResolver(PlatformTransaction(database.role("app_runtime")), ttl) { nanos.get() }
            val id = UUID.randomUUID()
            owner.update("INSERT INTO platform.tenants (id, name, status, plan) VALUES ('$id', 'tenant', 'ACTIVE', 'FREE')")
            owner.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES ('acme.idp.test', '$id')")

            fun create() =
                resolver.resolve("acme.idp.test").shouldNotBeNull().let { tenant ->
                    SecurityContext.with(admin) {
                        TenantContext.with(tenant.context().copy(entitlements = tenant.entitlements)) {
                            decorator.around(CreateGroup()) { "done" }
                        }
                    }
                }

            shouldThrow<FeatureRequiredException> { create() }
            owner.update("UPDATE platform.tenants SET plan = 'HUB' WHERE id = '$id'")

            nanos.addAndGet(ttl.minusSeconds(1).toNanos())
            shouldThrow<FeatureRequiredException> { create() }

            nanos.addAndGet(Duration.ofSeconds(1).toNanos())
            create() shouldBe "done"
        }
    })
