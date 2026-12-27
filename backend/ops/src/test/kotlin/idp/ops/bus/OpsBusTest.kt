package idp.ops.bus

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.command.AddPasskey
import idp.audience.operator.application.command.ApproveCatalogChange
import idp.audience.operator.application.command.ApproveOperatorChange
import idp.audience.operator.application.command.ApproveRequest
import idp.audience.operator.application.command.BeginPasskeyAddition
import idp.audience.operator.application.command.BreakGlassAddOperator
import idp.audience.operator.application.command.BreakGlassGrantApprover
import idp.audience.operator.application.command.BreakGlassReenrolOperator
import idp.audience.operator.application.command.CancelCatalogChange
import idp.audience.operator.application.command.CancelOperatorChange
import idp.audience.operator.application.command.OperatorChangeKind
import idp.audience.operator.application.command.RejectCatalogChange
import idp.audience.operator.application.command.RejectOperatorChange
import idp.audience.operator.application.command.RejectRequest
import idp.audience.operator.application.command.RemovePasskey
import idp.audience.operator.application.command.RevokeProductKey
import idp.audience.operator.application.command.SubmitCatalogChange
import idp.audience.operator.application.command.SubmitOperatorChange
import idp.audience.operator.application.command.SuspendProduct
import idp.audience.operator.application.command.VetoCatalogChange
import idp.audience.operator.application.command.VetoOperatorChange
import idp.audience.operator.application.command.VetoRequest
import idp.audience.operator.application.query.GetCatalogChange
import idp.audience.operator.application.query.GetOperatorChange
import idp.audience.operator.application.query.GetProduct
import idp.audience.operator.application.query.ListCatalogChanges
import idp.audience.operator.application.query.ListOperatorChanges
import idp.audience.operator.application.query.ListOperators
import idp.audience.operator.application.query.ListPasskeys
import idp.audience.operator.application.query.ListProducts
import idp.ops.OpsApplication
import idp.ops.OpsClient
import idp.ops.OpsEnvironment
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.Message
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.TenantContext
import idp.tenancy.application.TenantRequestNotFound
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.springframework.boot.SpringApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass

private val MANAGE = Permission("tenants.manage")
private val SUPPORT = Role("support")
private val ADMIN = Role("admin")

/** A message of the operator audience, the permission it needs, and whether the API role and the CLI role hold it. */
private class Grant(
    val message: KClass<out Message<*>>,
    val permission: String,
    val operator: Boolean,
    val cli: Boolean,
)

private val operatorGrants =
    listOf(
        Grant(ListOperators::class, "operators.read", operator = true, cli = true),
        Grant(ListOperatorChanges::class, "operators.read", operator = true, cli = true),
        Grant(GetOperatorChange::class, "operators.read", operator = true, cli = true),
        Grant(SubmitOperatorChange::class, "operators.request", operator = true, cli = false),
        Grant(CancelOperatorChange::class, "operators.request", operator = true, cli = false),
        Grant(ApproveOperatorChange::class, "operators.approve", operator = true, cli = false),
        Grant(RejectOperatorChange::class, "operators.approve", operator = true, cli = false),
        Grant(VetoOperatorChange::class, "operators.veto", operator = true, cli = false),
        Grant(ListProducts::class, "catalog.read", operator = true, cli = true),
        Grant(GetProduct::class, "catalog.read", operator = true, cli = true),
        Grant(ListCatalogChanges::class, "catalog.read", operator = true, cli = true),
        Grant(GetCatalogChange::class, "catalog.read", operator = true, cli = true),
        Grant(SubmitCatalogChange::class, "catalog.submit", operator = true, cli = false),
        Grant(CancelCatalogChange::class, "catalog.submit", operator = true, cli = false),
        Grant(ApproveCatalogChange::class, "catalog.approve", operator = true, cli = false),
        Grant(RejectCatalogChange::class, "catalog.approve", operator = true, cli = false),
        Grant(VetoCatalogChange::class, "catalog.veto", operator = true, cli = false),
        Grant(SuspendProduct::class, "catalog.protect", operator = true, cli = false),
        Grant(RevokeProductKey::class, "catalog.protect", operator = true, cli = false),
        Grant(BreakGlassAddOperator::class, "operators.break_glass", operator = false, cli = true),
        Grant(BreakGlassReenrolOperator::class, "operators.break_glass", operator = false, cli = true),
        Grant(BreakGlassGrantApprover::class, "operators.break_glass", operator = false, cli = true),
        Grant(ListPasskeys::class, "operators.own_passkeys", operator = true, cli = false),
        Grant(BeginPasskeyAddition::class, "operators.own_passkeys", operator = true, cli = false),
        Grant(AddPasskey::class, "operators.own_passkeys", operator = true, cli = false),
        Grant(RemovePasskey::class, "operators.own_passkeys", operator = true, cli = false),
    )

private class ApproveTenant : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

private val handled = AtomicInteger()

@Configuration(proxyBeanMethods = false)
private class ProbeOperator {
    @Bean
    fun securityConfig(): SecurityConfig =
        object : SecurityConfig {
            override val permissions = mapOf<KClass<out Message<*>>, Permission?>(ApproveTenant::class to MANAGE)
            override val roles = mapOf(ADMIN to setOf(MANAGE))
        }

    @Bean
    fun handler(): MessageHandler<ApproveTenant, Unit> =
        object : MessageHandler<ApproveTenant, Unit> {
            override val messageType = ApproveTenant::class

            override fun handle(message: ApproveTenant) {
                handled.incrementAndGet()
            }
        }
}

@RestController
private class ProbeOperatorEndpoint(
    private val bus: CommandBus,
) {
    @GetMapping("/probe")
    fun probe() = bus.dispatch(ApproveTenant())
}

class OpsBusTest :
    FunSpec({
        val environment = OpsEnvironment()
        val sql = environment.sql
        val application =
            SpringApplication(
                OpsApplication::class.java,
                ProbeOperator::class.java,
                ProbeOperatorEndpoint::class.java,
            ).run(*environment.arguments)
        val bus = application.getBean(CommandBus::class.java)
        val oncall = environment.operatorSession()

        afterSpec { application.close() }

        beforeTest {
            handled.set(0)
            sql.update("DELETE FROM platform.operator_audit")
        }

        fun column(name: String): String? = sql.queryForObject("SELECT $name FROM platform.operator_audit", String::class.java)

        test("a denial without a tenant context lands in platform.operator_audit") {
            TenantContext.currentOrNull().shouldBeNull()

            shouldThrow<AccessDeniedException> {
                SecurityContext.with(Principal(Actor.Operator("oncall"), SUPPORT)) { bus.dispatch(ApproveTenant()) }
            }

            handled.get() shouldBe 0
            column("actor") shouldBe "oncall"
            column("action") shouldBe "access.denied"
            column("tenant_id").shouldBeNull()
            column("details") shouldContain "ApproveTenant"
        }

        test("a denial without a principal is recorded as anonymous and answers 401") {
            val response = OpsClient(application.environment.getProperty("local.server.port")).get("/probe")

            response.status shouldBe 401
            column("actor") shouldBe "anonymous"
        }

        test("a granted message reaches its handler in the platform transaction") {
            SecurityContext.with(Principal(Actor.Operator("oncall"), ADMIN)) { bus.dispatch(ApproveTenant()) }

            handled.get() shouldBe 1
            sql.queryForObject("SELECT count(*) FROM platform.operator_audit", Int::class.java) shouldBe 0
        }

        test("the role of the CLI can neither approve, reject nor veto, and the role of an operator can") {
            val cli = Principal(Actor.Operator("cli"), OperatorSecurityConfig.OPERATOR_CLI)
            val unknown = UUID.randomUUID()

            shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { bus.dispatch(ApproveRequest(unknown)) } }
            shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { bus.dispatch(RejectRequest(unknown, "no")) } }
            shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { bus.dispatch(VetoRequest(unknown, "no")) } }
            shouldThrow<TenantRequestNotFound> { SecurityContext.with(oncall) { bus.dispatch(ApproveRequest(unknown)) } }
            shouldThrow<TenantRequestNotFound> { SecurityContext.with(oncall) { bus.dispatch(RejectRequest(unknown, "no")) } }
            shouldThrow<TenantRequestNotFound> { SecurityContext.with(oncall) { bus.dispatch(VetoRequest(unknown, "no")) } }

            sql.queryForList("SELECT actor, action FROM platform.operator_audit").map { it["actor"] to it["action"] } shouldBe
                List(3) { "cli" to "access.denied" }
        }

        test("only the role of an operator holds tenants.veto") {
            val veto = OperatorSecurityConfig.permissions.getValue(VetoRequest::class).shouldNotBeNull()

            veto.name shouldBe "tenants.veto"
            (veto in OperatorSecurityConfig.roles.getValue(OperatorSecurityConfig.OPERATOR)) shouldBe true
            (veto in OperatorSecurityConfig.roles.getValue(OperatorSecurityConfig.OPERATOR_CLI)) shouldBe false
        }

        operatorGrants.forEach { grant ->
            test("${grant.message.simpleName} needs ${grant.permission}: API role ${grant.operator}, CLI role ${grant.cli}") {
                val config = OperatorSecurityConfig
                val permission = config.permissions.getValue(grant.message).shouldNotBeNull()

                permission.name shouldBe grant.permission
                (permission in config.roles.getValue(OperatorSecurityConfig.OPERATOR)) shouldBe grant.operator
                (permission in config.roles.getValue(OperatorSecurityConfig.OPERATOR_CLI)) shouldBe grant.cli
            }
        }

        test("the role of the CLI never submits, cancels, approves, rejects or vetoes an operator change, and each refusal is recorded") {
            val cli = Principal(Actor.Operator("cli"), OperatorSecurityConfig.OPERATOR_CLI)
            val unknown = UUID.randomUUID()

            listOf(
                SubmitOperatorChange(OperatorChangeKind.ADD, "Mallory", "mallory@platform.example"),
                CancelOperatorChange(unknown),
                ApproveOperatorChange(unknown),
                RejectOperatorChange(unknown, "no"),
                VetoOperatorChange(unknown, "no"),
            ).forEach { message ->
                val failure = shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { bus.dispatch(message) } }
                failure.authenticated shouldBe true
            }

            sql.queryForList("SELECT actor, action FROM platform.operator_audit").map { it["actor"] to it["action"] } shouldBe
                List(5) { "cli" to "access.denied" }
            sql.queryForObject("SELECT count(*) FROM platform.operator_changes", Int::class.java) shouldBe 0
        }

        test("the role of the API never uses the break-glass") {
            val operator = Principal(Actor.Operator(UUID.randomUUID().toString()), OperatorSecurityConfig.OPERATOR)

            shouldThrow<AccessDeniedException> {
                SecurityContext.with(operator) { bus.dispatch(BreakGlassAddOperator("Mallory", "mallory@platform.example")) }
            }
            shouldThrow<AccessDeniedException> {
                SecurityContext.with(operator) { bus.dispatch(BreakGlassReenrolOperator(UUID.randomUUID())) }
            }
            shouldThrow<AccessDeniedException> {
                SecurityContext.with(operator) { bus.dispatch(BreakGlassGrantApprover(UUID.randomUUID())) }
            }

            sql.queryForList("SELECT action FROM platform.operator_audit", String::class.java) shouldBe List(3) { "access.denied" }
            val mallory = "SELECT count(*) FROM platform.operators WHERE email = 'mallory@platform.example'"
            sql.queryForObject(mallory, Int::class.java) shouldBe 0
        }
    })
