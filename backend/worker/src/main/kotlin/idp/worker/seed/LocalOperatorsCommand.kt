package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.operators.application.ApprovalRules
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEmailDomains
import idp.operators.application.OperatorsService
import idp.sharedkernel.domain.isRefusal
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.io.PrintStream
import java.time.Duration
import java.util.UUID

const val LOCAL_OPERATORS = "local-operators"

private const val SUCCESS = 0
private const val REFUSED = 1
private const val NOT_LOCAL = 2
private const val REMOVED = "REMOVED"

/**
 * So many approvals that the break-glass always finds too few operators to give them, and no cap, so every local operator approves,
 * however many a machine piled up.
 */
private val NO_QUORUM = ApprovalRules(Int.MAX_VALUE - 1, Int.MAX_VALUE, Duration.ZERO)

/**
 * The operators of local scripts and e2e. Each address becomes an invited approver, new or put back to invited with its passkeys, links
 * and sessions gone, and `worker` mails it a link that lands in Mailpit. Repeatable, so every run enrols fresh virtual authenticators.
 * It goes through the break-glass as `local-seed` with no quorum or cap to stop it, on the provisioner connection, since `worker_runtime`
 * writes no operator. The display name is the address, which is unique already. No deployed profile has this.
 */
class LocalOperatorsCommand(
    private val operators: OperatorsService,
    private val changes: OperatorChangesService,
) {
    fun run(
        emails: List<String>,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
    ): Int {
        var refused = 0
        for (email in emails) {
            try {
                out.println("invited $email ${invite(email)}")
            } catch (failure: RuntimeException) {
                if (!failure.isRefusal()) throw failure
                err.println("refused $email: ${failure.javaClass.simpleName}")
                refused++
            }
        }
        return if (refused == 0) SUCCESS else REFUSED
    }

    private fun invite(email: String): UUID {
        val held = operators.operators().find { it.status != REMOVED && it.email.equals(email, ignoreCase = true) }
        val id =
            if (held == null) {
                changes.breakGlassAdd(email, email, LOCAL_AUTHOR)
            } else {
                changes.breakGlassReenrol(held.id, LOCAL_AUTHOR)
                held.id
            }
        if (held?.approver != true) changes.breakGlassGrantApprover(id, LOCAL_AUTHOR)
        return id
    }
}

/** The only source of the one-off run, outside the scan of `WorkerApplication`: it starts neither the outbox, the jobs nor the seed. */
class LocalOperatorsSetup {
    @Bean
    @Profile(LOCAL_ONLY)
    fun localOperatorsCommand(
        @Value("\${idp.provisioner.url}") url: String,
        @Value("\${idp.provisioner.username}") username: String,
        @Value("\${idp.provisioner.password}") password: String,
        @Value("\${idp.ops.operator-email-domains}") emailDomains: List<String>,
        @Value("\${idp.ops.change-delay}") changeDelay: Duration,
    ): LocalOperatorsCommand {
        val platform = PlatformTransaction(DriverManagerDataSource(url, username, password))
        val audit = OperatorAuditService(platform)
        val changes = OperatorChangesService(platform, audit, OutboxPublisher(), OperatorEmailDomains(emailDomains), NO_QUORUM, changeDelay)
        return LocalOperatorsCommand(OperatorsService(platform, audit), changes)
    }
}

/** An argument that starts with `--` is a setting of Spring, any other an address. */
fun runLocalOperators(
    vararg arguments: String,
    out: PrintStream = System.out,
    err: PrintStream = System.err,
): Int {
    val (settings, emails) = arguments.partition { it.startsWith("--") }
    if (emails.isEmpty()) {
        err.println("usage: $LOCAL_OPERATORS <email>...")
        return REFUSED
    }
    return SpringApplicationBuilder(LocalOperatorsSetup::class.java)
        .web(WebApplicationType.NONE)
        .run(*settings.toTypedArray())
        .use { context ->
            val command = context.getBeanProvider(LocalOperatorsCommand::class.java).ifAvailable
            if (command == null) {
                err.println("refused: $LOCAL_OPERATORS runs only in the local profile")
                NOT_LOCAL
            } else {
                command.run(emails, out, err)
            }
        }
}
