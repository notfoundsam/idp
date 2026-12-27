package idp.audience.admin.application.query

import idp.audit.application.AuditCursor
import idp.audit.application.AuditEntryView
import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.util.UUID

/** [products] names those that acted, by id. */
class Journal(
    val entries: List<AuditEntryView>,
    val products: Map<UUID, String>,
)

class ReadJournal(
    val limit: Int,
    val before: AuditCursor?,
    val target: AuditTarget?,
) : Query<Journal>

class ReadJournalHandler(
    private val audit: AuditService,
    private val federation: FederationService,
) : MessageHandler<ReadJournal, Journal> {
    override val messageType = ReadJournal::class

    override fun handle(message: ReadJournal): Journal {
        val entries = audit.read(message.limit, message.before, message.target)
        return Journal(entries, federation.namesOfActors(entries))
    }
}

/** Asked only when a product acted, which most pages do not need. */
internal fun FederationService.namesOfActors(entries: List<AuditEntryView>): Map<UUID, String> =
    if (entries.any { it.actor is Actor.Product }) productNames() else emptyMap()
