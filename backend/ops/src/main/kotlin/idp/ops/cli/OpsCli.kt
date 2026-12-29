package idp.ops.cli

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.OutsideWorkingHours
import idp.audience.operator.application.command.BreakGlassAddOperator
import idp.audience.operator.application.command.BreakGlassGrantApprover
import idp.audience.operator.application.command.BreakGlassReenrolOperator
import idp.audience.operator.application.command.CancelOffboarding
import idp.audience.operator.application.command.CancelRequest
import idp.audience.operator.application.command.OffboardTenant
import idp.audience.operator.application.command.RequestAdminReinvite
import idp.audience.operator.application.command.RequestEntitlements
import idp.audience.operator.application.command.ResumeTenant
import idp.audience.operator.application.command.SubmitTenantRequest
import idp.audience.operator.application.command.SuspendTenant
import idp.audience.operator.application.query.GetRequest
import idp.audience.operator.application.query.GetTenant
import idp.audience.operator.application.query.ListOperators
import idp.audience.operator.application.query.ListRequests
import idp.audience.operator.application.query.RequestResponse
import idp.audience.operator.application.query.RequestedEntitlements
import idp.operators.application.ApproverCapReached
import idp.operators.application.BreakGlassNotNeeded
import idp.ops.OpsApplication
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.KeyManagementException
import idp.sharedkernel.domain.isRefusal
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
private const val OPTION = "--"
private const val SUBDOMAIN = "subdomain"
private const val CUSTOMER_REF = "customer-ref"
private const val GRANT = "grant"
private const val LIMIT = "limit"

/** What follows the name of an operation: positional arguments, and options that each take the value after them. */
private class Arguments(
    val positional: List<String>,
    private val options: Map<String, List<String>>,
) {
    fun all(option: String): List<String> = options[option].orEmpty()

    fun single(option: String): String? = all(option).also { if (it.size > 1) throw BadArgument() }.singleOrNull()
}

private class Operation(
    val arguments: String,
    private val count: IntRange,
    private val options: Set<String> = emptySet(),
    val run: (Arguments) -> String,
) {
    constructor(arguments: String, run: (Arguments) -> String) : this(arguments, arguments.split(' ').size.let { it..it }, run = run)

    fun parse(args: List<String>): Arguments {
        val positional = mutableListOf<String>()
        val given = mutableMapOf<String, MutableList<String>>()
        val rest = args.iterator()
        while (rest.hasNext()) {
            val argument = rest.next()
            if (!argument.startsWith(OPTION)) {
                positional += argument
                continue
            }
            val option = argument.removePrefix(OPTION)
            if (option !in options || !rest.hasNext()) throw BadArgument()
            given.getOrPut(option, ::mutableListOf) += rest.next()
        }
        if (positional.size !in count) throw BadArgument()
        return Arguments(positional, given)
    }
}

private class BadArgument : RuntimeException()

private fun choices(values: List<Enum<*>>) = values.joinToString("|", "<", ">") { it.name }

private val ENTITLEMENT_OPTIONS = "[$OPTION$GRANT ${choices(Feature.entries)}]... [$OPTION$LIMIT ${choices(Limit.entries)}=<value>]..."

/**
 * IAM admits whoever starts this container, so it works while the IdP is down.
 * It takes the same way through the bus as the API: Security decides, and handlers audit under the actor proved by IAM.
 * It submits tenant requests and never approves them. It never submits an operator change: it adds or re-enrols an operator or makes
 * one an approver only by the break-glass, while too few operators or approvers can log in to approve one.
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
            "request-tenant" to
                Operation(
                    "<company> <contact> ${choices(Plan.entries)} [$OPTION$SUBDOMAIN <subdomain>] [$OPTION$CUSTOMER_REF <reference>] " +
                        ENTITLEMENT_OPTIONS,
                    3..3,
                    setOf(SUBDOMAIN, CUSTOMER_REF, GRANT, LIMIT),
                ) { arguments ->
                    val (company, contact, plan) = arguments.positional
                    val request =
                        SubmitTenantRequest(
                            company,
                            arguments.single(CUSTOMER_REF),
                            arguments.single(SUBDOMAIN),
                            contact,
                            enumOf<Plan>(plan),
                            grantsOf(arguments),
                            overridesOf(arguments),
                        )
                    "request ${commands.dispatch(request)}"
                },
            "request-entitlements" to
                Operation("<tenant-id> ${choices(Plan.entries)} $ENTITLEMENT_OPTIONS", 2..2, setOf(GRANT, LIMIT)) { arguments ->
                    val (id, plan) = arguments.positional
                    val request = RequestEntitlements(idOf(id), enumOf<Plan>(plan), grantsOf(arguments), overridesOf(arguments))
                    "request ${commands.dispatch(request)}"
                },
            "request-reinvite" to
                Operation("<tenant-id> <contact>") { arguments ->
                    val (id, contact) = arguments.positional
                    "request ${commands.dispatch(RequestAdminReinvite(idOf(id), contact))}"
                },
            "requests" to
                Operation("[status]", 0..1) { arguments ->
                    queries.ask(ListRequests(arguments.positional.singleOrNull())).requests.joinToString("\n") { it.line() }
                },
            "request" to
                Operation("<request-id>") { arguments ->
                    queries.ask(GetRequest(idOf(arguments.positional.single()))).line()
                },
            "cancel" to
                Operation("<request-id>") { arguments ->
                    val id = arguments.positional.single()
                    commands.dispatch(CancelRequest(idOf(id)))
                    "cancelled $id"
                },
            "suspend" to
                Operation("<tenant-id>") { arguments ->
                    val id = arguments.positional.single()
                    commands.dispatch(SuspendTenant(idOf(id)))
                    "suspended $id"
                },
            "resume" to
                Operation("<tenant-id>") { arguments ->
                    val id = arguments.positional.single()
                    commands.dispatch(ResumeTenant(idOf(id)))
                    "resumed $id"
                },
            "offboard" to
                Operation("<tenant-id>") { arguments ->
                    val id = arguments.positional.single()
                    "offboarding $id, deletion after ${commands.dispatch(OffboardTenant(idOf(id)))}"
                },
            "cancel-offboarding" to
                Operation("<tenant-id>") { arguments ->
                    val id = arguments.positional.single()
                    commands.dispatch(CancelOffboarding(idOf(id)))
                    "offboarding cancelled for $id"
                },
            "tenant" to
                Operation("<tenant-id>") { arguments ->
                    val tenant = queries.ask(GetTenant(idOf(arguments.positional.single())))
                    "id=${tenant.id} name=${tenant.name} status=${tenant.status} provisioningStep=${tenant.provisioningStep} " +
                        "offboardingAfter=${tenant.offboardingAfter} plan=${tenant.plan} grants=${tenant.grants} " +
                        "overrides=${tenant.overrides} features=${tenant.entitlements.features} limits=${tenant.entitlements.limits} " +
                        "products=${tenant.products.map { "${it.id}:${it.state}" }}"
                },
            "operators" to
                Operation("", 0..0) {
                    queries.ask(ListOperators()).joinToString("\n") {
                        "id=${it.id} name=${it.displayName} email=${it.email} status=${it.status} invitedUntil=${it.invitedUntil} " +
                            "addedVia=${it.addedVia} createdAt=${it.createdAt} approver=${it.approver} " +
                            "approverSince=${it.approverSince}"
                    }
                },
            "break-glass-add" to
                Operation("<display-name> <email>") { arguments ->
                    val (displayName, email) = arguments.positional
                    "operator ${commands.dispatch(BreakGlassAddOperator(displayName, email))} invited"
                },
            "break-glass-reenrol" to
                Operation("<operator-id>") { arguments ->
                    val id = arguments.positional.single()
                    commands.dispatch(BreakGlassReenrolOperator(idOf(id)))
                    "operator $id invited again"
                },
            "break-glass-grant-approver" to
                Operation("<operator-id>") { arguments ->
                    val id = arguments.positional.single()
                    commands.dispatch(BreakGlassGrantApprover(idOf(id)))
                    "operator $id is an approver"
                },
        )

    fun run(args: List<String>): Int {
        if (args == listOf(KMS_CHECK)) return checkKms()
        val operation = operations[args.firstOrNull()] ?: return usage()
        return try {
            val arguments = operation.parse(args.drop(1))
            val principal = Principal(Actor.Operator(identity.name()), OperatorSecurityConfig.OPERATOR_CLI)
            out.println(SecurityContext.with(principal) { operation.run(arguments) })
            SUCCESS
        } catch (_: BadArgument) {
            usage()
        } catch (failure: RuntimeException) {
            if (!failure.isRefusal()) throw failure
            err.println("refused: ${failure.javaClass.simpleName}")
            if (failure is BreakGlassNotNeeded || failure is ApproverCapReached || failure is OutsideWorkingHours) {
                err.println(failure.message)
            }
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

    private fun grantsOf(arguments: Arguments): Set<Feature> = arguments.all(GRANT).map { enumOf<Feature>(it) }.toSet()

    /** `MAX_USERS=5` each, a limit at most once. */
    private fun overridesOf(arguments: Arguments): Map<Limit, Long> {
        val overrides =
            arguments.all(LIMIT).map {
                val (limit, value) = it.split('=', limit = 2).takeIf { parts -> parts.size == 2 } ?: throw BadArgument()
                enumOf<Limit>(limit) to (value.toLongOrNull() ?: throw BadArgument())
            }
        if (overrides.map { it.first }.toSet().size != overrides.size) throw BadArgument()
        return overrides.toMap()
    }

    /**
     * The contact shows as its domain alone, as the API shows it. The output reaches the logs, so of a rejection reason, which is
     * what an operator wrote about a customer, it shows only whether there is one: the API shows the text.
     */
    private fun RequestResponse.line() =
        "id=$id kind=$kind status=$status author=$author tenantId=$tenantId company=$companyName customerRef=$customerRef " +
            "subdomain=$subdomain contact=$contactMask from=${from?.line()} to=${to?.line()} " +
            "approvals=${approvals.map { it.operator }}/$requiredApprovals decidedBy=$decidedBy decidedAt=$decidedAt " +
            "reason=${if (reason == null) "none" else "given"} createdAt=$createdAt"

    private fun RequestedEntitlements.line() = "{plan=$plan grants=$grants overrides=$overrides products=${products.map { it.id }}}"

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
        operations.forEach { (name, operation) -> err.println("  $CLI_COMMAND $name ${operation.arguments}".trimEnd()) }
        err.println("  $CLI_COMMAND $KMS_CHECK")
        return USAGE
    }
}

fun runCli(
    operation: List<String>,
    vararg settings: String,
): Int =
    SpringApplicationBuilder(OpsApplication::class.java)
        .web(WebApplicationType.NONE)
        .run(*settings)
        .use { it.getBean(OpsCli::class.java).run(operation) }
