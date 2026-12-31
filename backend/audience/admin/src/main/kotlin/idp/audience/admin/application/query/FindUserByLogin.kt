package idp.audience.admin.application.query

import idp.identity.application.IdentityService
import idp.identity.application.UserView
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query

/**
 * Only a whole email or username finds a user: both are stored encrypted, and a blind index matches nothing less. Not a data class:
 * `toString` must not print the login.
 */
class FindUserByLogin(
    val login: String,
) : Query<UserView?>

class FindUserByLoginHandler(
    private val identity: IdentityService,
) : MessageHandler<FindUserByLogin, UserView?> {
    override val messageType = FindUserByLogin::class

    override fun handle(message: FindUserByLogin): UserView? = identity.findByLogin(message.login)
}
