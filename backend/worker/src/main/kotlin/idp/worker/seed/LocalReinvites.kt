package idp.worker.seed

import idp.sharedkernel.domain.isRefusal
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyService
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.PrintStream
import java.util.UUID

const val REINVITE_LOCAL = "reinvite-local"

private const val SUCCESS = 0
private const val REFUSED = 1
private const val NOT_LOCAL = 2

/**
 * The re-invites of e2e in one run, since the operator CLI starts a JVM for each: requested as `local-seed` and approved by the
 * [LocalApprover], so they take the way of any other re-invite. What an earlier run left pending is settled first and stops none of
 * them. No deployed profile has this.
 */
class LocalReinvites(
    private val tenancy: TenancyService,
) {
    fun run(
        contacts: List<Pair<UUID, String>>,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
    ): Int {
        val approver = LocalApprover(tenancy, out, err)
        approver.run()
        val refused = contacts.count { (tenant, contact) -> !request(tenant, contact, out, err) }
        val approved = approver.run()
        return if (refused == 0) approved else REFUSED
    }

    private fun request(
        tenant: UUID,
        contact: String,
        out: PrintStream,
        err: PrintStream,
    ): Boolean =
        try {
            out.println("requested $contact ${tenancy.requestReinvite(tenant, contact, LOCAL_AUTHOR, RequestChannel.API)}")
            true
        } catch (failure: RuntimeException) {
            if (!failure.isRefusal()) throw failure
            err.println("refused $contact: ${failure.javaClass.simpleName}")
            false
        }
}

/** A tenant id starts the addresses of that tenant. Null when an address comes before any tenant or a tenant has none. */
private fun contactsOf(arguments: List<String>): List<Pair<UUID, String>>? {
    val contacts = mutableListOf<Pair<UUID, String>>()
    var tenant: UUID? = null
    var named = 0
    for (argument in arguments) {
        if ('@' in argument) {
            contacts += (tenant ?: return null) to argument
        } else {
            if (tenant != null && contacts.size == named) return null
            named = contacts.size
            tenant = runCatching { UUID.fromString(argument) }.getOrNull() ?: return null
        }
    }
    return contacts.takeIf { it.size > named }
}

/** An argument that starts with `--` is a setting of Spring. */
fun runLocalReinvites(
    vararg arguments: String,
    out: PrintStream = System.out,
    err: PrintStream = System.err,
): Int {
    val (settings, rest) = arguments.partition { it.startsWith("--") }
    val contacts = contactsOf(rest)
    if (contacts == null) {
        err.println("usage: $REINVITE_LOCAL (<tenant-id> <contact>...)...")
        return REFUSED
    }
    return SpringApplicationBuilder(LocalApproval::class.java)
        .web(WebApplicationType.NONE)
        .run(*settings.toTypedArray())
        .use { context ->
            val reinvites = context.getBeanProvider(LocalReinvites::class.java).ifAvailable
            if (reinvites == null) {
                err.println("refused: $REINVITE_LOCAL runs only in the local profile")
                NOT_LOCAL
            } else {
                reinvites.run(contacts, out, err)
            }
        }
}
