package idp.audience.admin.web

import idp.identity.application.PersonView
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import java.util.UUID

/** The members of a group and the users of a Service Provider come in pages of this size, by ID. */
internal const val PEOPLE_PAGE = 100

/** Not a data class: `toString` must not print the email or the name. */
class ListedUserResponse(
    val id: UUID,
    val email: String,
    val name: String?,
    val role: UserRole,
    val status: UserStatus,
)

internal fun PersonView.response() = ListedUserResponse(user.id, email, name, user.role, user.status)

/** [read] holds one more than a page shows, when there is a next one. */
internal fun <R> peoplePage(
    read: List<PersonView>,
    response: (List<ListedUserResponse>, UUID?) -> R,
): R {
    val page = read.take(PEOPLE_PAGE)
    return response(page.map { it.response() }, if (read.size > PEOPLE_PAGE) page.last().user.id else null)
}
