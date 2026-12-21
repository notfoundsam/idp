package idp.ops.cli

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.command.ApproveApplication
import idp.audience.operator.application.command.BootstrapServiceTenant
import idp.audience.operator.application.command.CancelOffboarding
import idp.audience.operator.application.command.ChangePlan
import idp.audience.operator.application.command.ClearLimitOverride
import idp.audience.operator.application.command.GrantFeature
import idp.audience.operator.application.command.OffboardTenant
import idp.audience.operator.application.command.OverrideLimit
import idp.audience.operator.application.command.ResumeTenant
import idp.audience.operator.application.command.RevokeFeature
import idp.audience.operator.application.command.SubmitApplication
import idp.audience.operator.application.command.SuspendTenant
import idp.audience.operator.application.command.reinvite.ReinviteAdmin
import idp.audience.operator.application.query.GetApplication
import idp.audience.operator.application.query.GetTenant
import idp.ops.OpsApplication
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.KeyManagementException
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.CallerIdentity
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.PrintStream
import java.util.UUID

const val CLI_COMMAND = "cli"
const val KMS_CHECK = "kms-check"

private const val SUCCESS = 0
private const val REFUSED = 1
private const val USAGE = 2
private const val KMS_UNAVAILABLE = 3
private const val CLEAR = "clear"

private class Operation(
    val arguments: String,
    val run: (List<String>) -> String,
) {
    val arity = arguments.split(' ').size
}

private class BadArgument : RuntimeException()

private fun choices(values: List<Enum<*>>) = values.joinToString("|", "<", ">") { it.name }

/**
 * IAM admits whoever starts this container, so it works while the IdP is down.
 * It takes the same way through the bus as the API: Security decides, and handlers audit under the actor proved by IAM.
 */
class OpsCli(
    private val commands: CommandBus,
    private val queries: QueryBus,
    private val identity: CallerIdentity,
    private val usePlatformKek: () -> Unit,
    private val out: PrintStream = System.out,
    private val err: PrintStream = System.err,
) {
    private val operations =
        mapOf(
            "submit" to
                Operation("<company> <subdomain> <contact>") { (company, subdomain, contact) ->
                    "application ${commands.dispatch(SubmitApplication(company, subdomain, contact))}"
                },
            "approve" to
                Operation("<application-id>") { (id) ->
                    commands.dispatch(ApproveApplication(idOf(id)))
                    "approved $id"
                },
            "suspend" to
                Operation("<tenant-id>") { (id) ->
                    commands.dispatch(SuspendTenant(idOf(id)))
                    "suspended $id"
                },
            "resume" to
                Operation("<tenant-id>") { (id) ->
                    commands.dispatch(ResumeTenant(idOf(id)))
                    "resumed $id"
                },
            "offboard" to
                Operation("<tenant-id>") { (id) ->
                    "offboarding $id, deletion after ${commands.dispatch(OffboardTenant(idOf(id)))}"
                },
            "cancel-offboarding" to
                Operation("<tenant-id>") { (id) ->
                    commands.dispatch(CancelOffboarding(idOf(id)))
                    "offboarding cancelled for $id"
                },
            "reinvite" to
                Operation("<tenant-id> <contact>") { (id, contact) ->
                    commands.dispatch(ReinviteAdmin(idOf(id), contact))
                    "reinvite requested for $id"
                },
            "tenant" to
                Operation("<tenant-id>") { (id) ->
                    val tenant = queries.ask(GetTenant(idOf(id)))
                    "id=${tenant.id} name=${tenant.name} status=${tenant.status} provisioningStep=${tenant.provisioningStep} " +
                        "offboardingAfter=${tenant.offboardingAfter} plan=${tenant.plan} grants=${tenant.grants} " +
                        "overrides=${tenant.overrides} features=${tenant.entitlements.features} limits=${tenant.entitlements.limits}"
                },
            "plan" to
                Operation("<tenant-id> ${choices(Plan.entries)}") { (id, plan) ->
                    commands.dispatch(ChangePlan(idOf(id), enumOf<Plan>(plan)))
                    "plan $plan for $id"
                },
            "grant" to
                Operation("<tenant-id> ${choices(Feature.entries)}") { (id, feature) ->
                    commands.dispatch(GrantFeature(idOf(id), enumOf<Feature>(feature)))
                    "granted $feature to $id"
                },
            "revoke" to
                Operation("<tenant-id> ${choices(Feature.entries)}") { (id, feature) ->
                    commands.dispatch(RevokeFeature(idOf(id), enumOf<Feature>(feature)))
                    "revoked $feature from $id"
                },
            "limit" to
                Operation("<tenant-id> ${choices(Limit.entries)} <value|$CLEAR>") { (id, limit, value) ->
                    if (value == CLEAR) {
                        commands.dispatch(ClearLimitOverride(idOf(id), enumOf<Limit>(limit)))
                        "$limit of $id follows the plan"
                    } else {
                        commands.dispatch(OverrideLimit(idOf(id), enumOf<Limit>(limit), value.toLongOrNull() ?: throw BadArgument()))
                        "$limit of $id is $value"
                    }
                },
            "application" to
                Operation("<application-id>") { (id) ->
                    val application = queries.ask(GetApplication(idOf(id)))
                    "id=${application.id} tenantId=${application.tenantId} company=${application.companyName} " +
                        "subdomain=${application.subdomain} contact=${application.contactMask} status=${application.status}"
                },
            "bootstrap" to
                Operation("<company> <contact>") { (company, contact) ->
                    val bootstrapped = commands.dispatch(BootstrapServiceTenant(company, contact))
                    "request ${bootstrapped.requestId} tenant ${bootstrapped.tenantId}"
                },
        )

    fun run(args: List<String>): Int {
        if (args == listOf(KMS_CHECK)) return checkKms()
        val operation = operations[args.firstOrNull()]
        if (operation == null || args.size - 1 != operation.arity) return usage()
        return try {
            val principal = Principal(Actor.Operator(identity.name()), OperatorSecurityConfig.OPERATOR_CLI)
            out.println(SecurityContext.with(principal) { operation.run(args.drop(1)) })
            SUCCESS
        } catch (_: BadArgument) {
            usage()
        } catch (failure: RuntimeException) {
            if (!failure.isRefusal()) throw failure
            err.println("refused: ${failure.javaClass.simpleName}")
            REFUSED
        }
    }

    private fun idOf(value: String): UUID =
        try {
            UUID.fromString(value)
        } catch (_: IllegalArgumentException) {
            throw BadArgument()
        }

    private inline fun <reified E : Enum<E>> enumOf(value: String): E =
        enumValues<E>().firstOrNull { it.name == value } ?: throw BadArgument()

    /** A release runs it before new tasks start: a task that cannot reach KMS cannot open the keys of a tenant. */
    private fun checkKms(): Int =
        try {
            usePlatformKek()
            out.println("platform KEK usable")
            SUCCESS
        } catch (failure: KeyManagementException) {
            err.println("kms unavailable: ${failure.javaClass.simpleName}")
            KMS_UNAVAILABLE
        }

    private fun usage(): Int {
        err.println("usage:")
        operations.forEach { (name, operation) -> err.println("  $CLI_COMMAND $name ${operation.arguments}") }
        err.println("  $CLI_COMMAND $KMS_CHECK")
        return USAGE
    }

    /** Exception texts can carry personal data, so the output names the type alone. */
    private fun RuntimeException.isRefusal() =
        this is DomainRuleViolation || this is NotFound || this is VersionConflictException || this is AccessDeniedException
}

fun runCli(
    operation: List<String>,
    vararg settings: String,
): Int =
    SpringApplicationBuilder(OpsApplication::class.java)
        .web(WebApplicationType.NONE)
        .run(*settings)
        .use { it.getBean(OpsCli::class.java).run(operation) }
