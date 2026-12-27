package idp.audience.admin.application.query

import idp.identity.application.DirectoryService
import idp.identity.application.DirectoryTokenService
import idp.identity.application.DirectoryTokenView
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query

/** [users] and [groups] count those a directory manages. */
class DirectoryCard(
    val tokens: List<DirectoryTokenView>,
    val users: Int,
    val groups: Int,
)

class GetDirectory : Query<DirectoryCard>

class GetDirectoryHandler(
    private val directory: DirectoryService,
    private val tokens: DirectoryTokenService,
) : MessageHandler<GetDirectory, DirectoryCard> {
    override val messageType = GetDirectory::class

    override fun handle(message: GetDirectory): DirectoryCard {
        val (users, groups) = directory.managedCounts()
        return DirectoryCard(tokens.tokens(), users, groups)
    }
}
