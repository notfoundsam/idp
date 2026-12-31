package idp.audience.login.application.command

import idp.audience.login.application.command.recovery.DEVICE_CODE
import idp.audience.login.application.command.recovery.tokenRefused
import idp.identity.application.DeviceCodeNotValid
import idp.identity.application.DeviceCodeService
import idp.identity.application.DeviceProof
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyAttestation
import idp.identity.application.PasskeyRegistrationOptions
import idp.identity.application.PasskeyService
import idp.identity.application.TotpService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope

/** Not a data class: `toString` must not print the login. [login] names the passkey on the new device. */
class DevicePasskeyOptions(
    val login: String,
    val options: PasskeyRegistrationOptions,
)

/** Not a data class: `toString` must not print the codes. Empty when the user kept the codes they had. */
class DeviceAdded(
    val recoveryCodes: List<String>,
)

class BeginDevicePasskey(
    val proof: DeviceProof,
) : Command<DevicePasskeyOptions> {
    override val transaction = TransactionScope.NONE
}

class BeginDevicePasskeyHandler(
    private val codes: DeviceCodeService,
    private val identity: IdentityService,
    private val passkeys: PasskeyService,
    private val audit: AuditLog,
) : MessageHandler<BeginDevicePasskey, DevicePasskeyOptions> {
    override val messageType = BeginDevicePasskey::class

    override fun handle(message: BeginDevicePasskey): DevicePasskeyOptions {
        val userId = codes.ownerOf(message.proof)
        val login = userId?.let(identity::loginsOf)?.shown
        if (userId == null || login == null) {
            audit.tokenRefused(DEVICE_CODE)
            throw DeviceCodeNotValid()
        }
        return DevicePasskeyOptions(login, passkeys.beginRegistration(userId))
    }
}

/** [host] is the one the tenant was resolved from, and it is the relying party. */
class FinishDevicePasskey(
    val proof: DeviceProof,
    val attestation: PasskeyAttestation,
    val host: String,
) : Command<DeviceAdded> {
    override val transaction = TransactionScope.NONE
}

class FinishDevicePasskeyHandler(
    private val codes: DeviceCodeService,
    private val totp: TotpService,
    private val audit: AuditLog,
) : MessageHandler<FinishDevicePasskey, DeviceAdded> {
    override val messageType = FinishDevicePasskey::class

    override fun handle(message: FinishDevicePasskey): DeviceAdded {
        val userId =
            try {
                codes.register(message.proof, message.attestation, message.host, clientIp())
            } catch (refused: DeviceCodeNotValid) {
                audit.tokenRefused(DEVICE_CODE)
                throw refused
            }
        return DeviceAdded(totp.recoveryCodesForNewFactor(userId, Actor.User(userId), clientIp()))
    }
}
