package idp.audience.login.web

import idp.audience.login.application.command.BeginDevicePasskey
import idp.audience.login.application.command.FinishDevicePasskey
import idp.identity.application.DeviceProof
import idp.identity.application.PasskeyAttestation
import idp.sharedkernel.bus.CommandBus
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/** A token of a scanned link, or a login and the code typed next to it. Not a data class: `toString` must not print them. */
class DeviceProofRequest(
    val token: String? = null,
    val login: String? = null,
    val code: String? = null,
)

class DevicePasskeyRequest(
    val proof: DeviceProofRequest,
    val passkey: PasskeyEnrollmentRequest,
)

/** Not a data class: `toString` must not print the login. */
class DevicePasskeyOptionsResponse(
    val login: String,
    val options: PasskeyEnrollmentOptionsResponse,
)

/** Not a data class: `toString` must not print the codes. */
class DeviceAddedResponse(
    val recoveryCodes: List<String>,
)

private fun DeviceProofRequest.proof(): DeviceProof =
    when {
        token != null && login == null && code == null -> DeviceProof.Link(token)
        token == null && login != null && code != null -> DeviceProof.Typed(login, code)
        else -> throw ResponseStatusException(HttpStatus.BAD_REQUEST)
    }

/** For a new device that a signed-in one let in. It belongs to no flow, and the device signs in with its passkey afterwards. */
@RestController
@RequestMapping("/api/device")
class DeviceController(
    private val commands: CommandBus,
) {
    @PostMapping("/passkey/options")
    fun options(
        @RequestBody request: DeviceProofRequest,
        http: HttpServletRequest,
    ): DevicePasskeyOptionsResponse {
        val begun = commands.dispatch(BeginDevicePasskey(request.proof()))
        return DevicePasskeyOptionsResponse(begun.login, begun.options.response(http.serverName))
    }

    @PostMapping("/passkey")
    fun passkey(
        @RequestBody request: DevicePasskeyRequest,
        http: HttpServletRequest,
    ): DeviceAddedResponse {
        val attestation = PasskeyAttestation(decoded(request.passkey.attestationObject), decoded(request.passkey.clientDataJson))
        return DeviceAddedResponse(
            commands.dispatch(FinishDevicePasskey(request.proof.proof(), attestation, http.serverName)).recoveryCodes,
        )
    }
}
