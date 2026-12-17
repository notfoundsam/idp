package idp.audience.admin.application.command

import idp.authentication.application.AuthenticationService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFreshAuthentication

/**
 * Free, so a tenant without `CUSTOM_POLICY` can still leave a policy saved under a former plan. The defaults may be weaker than that
 * policy, so a stolen session alone must not be enough. Returns the new version.
 */
class ResetPolicy(
    val version: Long,
) : Command<Long>,
    RequiresFreshAuthentication

class ResetPolicyHandler(
    private val authentication: AuthenticationService,
) : MessageHandler<ResetPolicy, Long> {
    override val messageType = ResetPolicy::class

    override fun handle(message: ResetPolicy): Long = authentication.resetPolicy(message.version, currentAdmin(), clientIp())
}
