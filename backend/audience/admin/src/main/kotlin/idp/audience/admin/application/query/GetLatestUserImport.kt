package idp.audience.admin.application.query

import idp.identity.application.UserImportService
import idp.identity.application.UserImportView
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query

class GetLatestUserImport : Query<UserImportView?>

class GetLatestUserImportHandler(
    private val imports: UserImportService,
) : MessageHandler<GetLatestUserImport, UserImportView?> {
    override val messageType = GetLatestUserImport::class

    override fun handle(message: GetLatestUserImport): UserImportView? = imports.latest()
}
