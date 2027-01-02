package idp.audience.admin.web

import idp.audience.admin.application.query.JournalKind
import idp.audience.admin.application.query.ReadJournal
import idp.audit.application.AuditCursor
import idp.audit.application.AuditEntryView
import idp.audit.application.AuditFilter
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.QueryBus
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.UUID

private const val DEFAULT_PAGE = 50
private const val MAX_PAGE = 100

private val REFERENCE = Regex("[2-9A-Z]{4}-[2-9A-Z]{4}")

enum class AuditTargetType(
    internal val stored: String,
) {
    USER(AuditTarget.USER),
    TENANT(AuditTarget.TENANT),
    SERVICE_PROVIDER(AuditTarget.SERVICE_PROVIDER),
    SIGNING_KEY(AuditTarget.SIGNING_KEY),
    GROUP(AuditTarget.GROUP),
    DIRECTORY_TOKEN(AuditTarget.DIRECTORY_TOKEN),
    USER_IMPORT(AuditTarget.USER_IMPORT),
}

/** Not a data class, for the same reason as [AuditJournalResponse]. `ip` and `details` are null once the key of the actor is destroyed, and the fact stays. */
class AuditEntryResponse(
    val id: UUID,
    val occurredAt: Instant,
    val action: String,
    val actorType: ActorType,
    val actorId: UUID?,
    val actorName: String?,
    val targetType: AuditTargetType?,
    val targetId: UUID?,
    val reference: String?,
    val ip: String?,
    val details: Map<String, String>?,
)

data class AuditCursorResponse(
    val before: Instant,
    val beforeId: UUID,
)

/** Not a data class: `toString` must not print the emails. [names] is keyed by the ID of what a target or the details point at. */
class AuditJournalResponse(
    val entries: List<AuditEntryResponse>,
    val names: Map<UUID, String>,
    val next: AuditCursorResponse?,
)

internal fun AuditEntryView.recordResponse(names: Map<UUID, String>): AuditEntryResponse {
    val (actorType, actorId) = actor.typeAndId()
    return AuditEntryResponse(
        id,
        occurredAt,
        action,
        actorType,
        actorId,
        actor.nameIn(names),
        target?.let { target -> AuditTargetType.entries.single { it.stored == target.type } },
        target?.id,
        reference,
        ip,
        details,
    )
}

/** A value that comes only with its pair would be ignored alone, so it is refused instead. */
internal fun <A, B> both(
    first: A?,
    second: B?,
): Pair<A, B>? {
    if ((first == null) != (second == null)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
    return if (first != null && second != null) first to second else null
}

@RestController
@RequestMapping("/api/admin")
class AdminAuditController(
    private val queries: QueryBus,
) {
    /** One more record than asked tells whether there is a next page. */
    @GetMapping("/audit")
    fun journal(
        @RequestParam("limit", required = false) limit: Int?,
        @RequestParam("before", required = false) before: Instant?,
        @RequestParam("beforeId", required = false) beforeId: UUID?,
        @RequestParam("targetType", required = false) targetType: AuditTargetType?,
        @RequestParam("targetId", required = false) targetId: UUID?,
        @RequestParam("personId", required = false) personId: UUID?,
        @RequestParam("kind", required = false) kind: JournalKind?,
        @RequestParam("from", required = false) from: Instant?,
        @RequestParam("until", required = false) until: Instant?,
        @RequestParam("reference", required = false) reference: String?,
    ): AuditJournalResponse {
        val size = limit ?: DEFAULT_PAGE
        if (size !in 1..MAX_PAGE) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        if (reference != null && !REFERENCE.matches(reference)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val cursor = both(before, beforeId)?.let { (time, id) -> AuditCursor(time, id) }
        val target = both(targetType, targetId)?.let { (type, id) -> AuditTarget(type.stored, id) }
        if (from != null && until != null && from >= until) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val journal = queries.ask(ReadJournal(size + 1, cursor, AuditFilter(target, personId, kind?.actions, from, until, reference)))
        val entries = journal.entries.take(size)
        val next = if (journal.entries.size > size) entries.last().let { AuditCursorResponse(it.occurredAt, it.id) } else null
        return AuditJournalResponse(entries.map { it.recordResponse(journal.names) }, journal.names, next)
    }
}
