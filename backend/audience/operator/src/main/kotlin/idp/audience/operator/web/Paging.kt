package idp.audience.operator.web

import idp.tenancy.application.ListedCursor
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.UUID

private const val MAX_PAGE = 100

/** The query parameters of the page after this one. */
data class CursorResponse(
    val before: Instant,
    val beforeId: UUID,
)

internal fun ListedCursor.response() = CursorResponse(createdAt, id)

internal fun pageSize(
    limit: Int?,
    default: Int,
): Int = (limit ?: default).also { if (it !in 1..MAX_PAGE) throw ResponseStatusException(HttpStatus.BAD_REQUEST) }

/** The two parts come together or not at all. */
internal fun cursor(
    before: Instant?,
    beforeId: UUID?,
): ListedCursor? {
    if ((before == null) != (beforeId == null)) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
    return if (before != null && beforeId != null) ListedCursor(before, beforeId) else null
}
