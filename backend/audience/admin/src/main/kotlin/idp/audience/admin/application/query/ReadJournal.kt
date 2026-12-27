package idp.audience.admin.application.query

import idp.audit.application.AuditCursor
import idp.audit.application.AuditEntryView
import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.identity.application.DirectoryTokenService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.util.UUID

/** [names] of the products and directory tokens that acted, by id. */
class Journal(
    val entries: List<AuditEntryView>,
    val names: Map<UUID, String>,
)

class ReadJournal(
    val limit: Int,
    val before: AuditCursor?,
    val target: AuditTarget?,
) : Query<Journal>

class ReadJournalHandler(
    private val audit: AuditService,
    federation: FederationService,
    tokens: DirectoryTokenService,
) : MessageHandler<ReadJournal, Journal> {
    private val names = ActorNames(federation, tokens)

    override val messageType = ReadJournal::class

    override fun handle(message: ReadJournal): Journal {
        val entries = audit.read(message.limit, message.before, message.target)
        return Journal(entries, names.of(entries))
    }
}

/** The names of the products and directory tokens that acted. Asked only when one did, which most pages do not need. */
internal class ActorNames(
    private val federation: FederationService,
    private val tokens: DirectoryTokenService,
) {
    fun of(entries: List<AuditEntryView>): Map<UUID, String> {
        val products = if (entries.any { it.actor is Actor.Product }) federation.productNames() else emptyMap()
        val directories = if (entries.any { it.actor is Actor.Directory }) tokens.names() else emptyMap()
        return products + directories
    }
}
