package idp.audience.admin.application.query

import idp.audit.application.AuditCursor
import idp.audit.application.AuditEntryView
import idp.audit.application.AuditFilter
import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.identity.application.DirectoryTokenService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.util.UUID

private const val GROUP_DETAIL = "group_id"
private const val SERVICE_DETAIL = "sp_id"

/** [names] of what the records point at by ID, as it is called now. What is gone has none. Not a data class: users are named by their login. */
class Journal(
    val entries: List<AuditEntryView>,
    val names: Map<UUID, String>,
)

class ReadJournal(
    val limit: Int,
    val before: AuditCursor?,
    val filter: AuditFilter,
) : Query<Journal>

/** Shows the addresses of people as a list of users does, so it leaves the same record. That comes after the read, or it would top it. */
class ReadJournalHandler(
    private val audit: AuditService,
    private val listed: ListedUsers,
    private val names: JournalNames,
) : MessageHandler<ReadJournal, Journal> {
    override val messageType = ReadJournal::class

    override fun handle(message: ReadJournal): Journal {
        val entries = audit.read(message.limit, message.before, message.filter)
        val named = names.of(entries)
        listed.record()
        return Journal(entries, named)
    }
}

/** Each kind of name is asked for only when a record needs it. */
class JournalNames(
    private val identity: IdentityService,
    private val groups: GroupService,
    private val federation: FederationService,
    private val tokens: DirectoryTokenService,
) {
    fun ofActors(entries: List<AuditEntryView>): Map<UUID, String> {
        val products = if (entries.any { it.actor is Actor.Product }) federation.productNames() else emptyMap()
        val directories = if (entries.any { it.actor is Actor.Directory }) tokens.names() else emptyMap()
        return products + directories + logins(entries.mapNotNull { (it.actor as? Actor.User)?.id })
    }

    fun of(entries: List<AuditEntryView>): Map<UUID, String> {
        val groupIds = entries.targets(AuditTarget.GROUP) + entries.details(GROUP_DETAIL)
        val serviceIds = entries.targets(AuditTarget.SERVICE_PROVIDER) + entries.details(SERVICE_DETAIL)
        val services = if (serviceIds.isEmpty()) emptyMap() else federation.serviceProviders().associate { it.id to it.name }
        val directories = if (entries.targets(AuditTarget.DIRECTORY_TOKEN).isEmpty()) emptyMap() else tokens.names()
        return ofActors(entries) +
            logins(entries.targets(AuditTarget.USER)) +
            groups.names(groupIds) +
            services.filterKeys(serviceIds.toSet()::contains) +
            directories
    }

    private fun logins(ids: List<UUID>): Map<UUID, String> {
        val distinct = ids.toSet()
        return if (distinct.isEmpty()) emptyMap() else identity.people(distinct).mapValues { it.value.logins.shown }
    }

    private fun List<AuditEntryView>.targets(type: String): List<UUID> =
        mapNotNull { entry -> entry.target?.takeIf { it.type == type }?.id }

    private fun List<AuditEntryView>.details(key: String): List<UUID> = mapNotNull { it.details?.get(key)?.let(UUID::fromString) }
}
