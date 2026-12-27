package idp.audience.admin.application.command

import idp.identity.application.UserImportService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/** Hands the file to `worker`, which checks it and touches nobody. */
@RequiresFeature(Feature.DIRECTORY_IMPORT)
class UploadUserImport(
    val content: ByteArray,
) : Command<UUID>,
    RequiresFreshAuthentication

class UploadUserImportHandler(
    private val imports: UserImportService,
) : MessageHandler<UploadUserImport, UUID> {
    override val messageType = UploadUserImport::class

    override fun handle(message: UploadUserImport): UUID = imports.upload(message.content, currentAdmin(), clientIp())
}

/** Creates users and lets them into groups, up to 10,000 at once, so a stolen session alone must not be enough. */
@RequiresFeature(Feature.DIRECTORY_IMPORT)
class StartUserImport(
    val importId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class StartUserImportHandler(
    private val imports: UserImportService,
) : MessageHandler<StartUserImport, Unit> {
    override val messageType = StartUserImport::class

    override fun handle(message: StartUserImport) = imports.start(message.importId, currentAdmin(), clientIp())
}

class CancelUserImport(
    val importId: UUID,
) : Command<Unit>

class CancelUserImportHandler(
    private val imports: UserImportService,
) : MessageHandler<CancelUserImport, Unit> {
    override val messageType = CancelUserImport::class

    override fun handle(message: CancelUserImport) = imports.cancel(message.importId, currentAdmin(), clientIp())
}
