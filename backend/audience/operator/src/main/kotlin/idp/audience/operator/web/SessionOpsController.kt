package idp.audience.operator.web

import idp.audience.operator.application.WorkingHours
import idp.audience.operator.application.command.BeginOperatorEnrolment
import idp.audience.operator.application.command.BeginOperatorLogin
import idp.audience.operator.application.command.FinishOperatorEnrolment
import idp.audience.operator.application.command.FinishOperatorLogin
import idp.operators.application.LoggedInOperator
import idp.operators.application.OperatorAssertion
import idp.operators.application.OperatorAttestation
import idp.operators.application.OperatorRegistrationOptions
import idp.sharedkernel.bus.CommandBus
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val RESIDENT_KEY = "required"
private const val USER_VERIFICATION = "required"
private const val ATTESTATION = "none"
private const val UNSIGNED_CHALLENGE_BYTES = 32

/**
 * The HTTP session of `ops`, kept by `ops` itself, so Spring Security stays out of this audience. It holds one challenge at a time
 * for a few minutes, and the operator once a login passed.
 */
interface OperatorSessions {
    fun keepChallenge(
        request: HttpServletRequest,
        challenge: ByteArray,
    )

    /** Null once taken, after it expired, or when none was handed out: a challenge works once. */
    fun takeChallenge(request: HttpServletRequest): ByteArray?

    /** Under a new session id. A login of the same operator in a live session refreshes its login time and keeps its absolute end. */
    fun start(
        request: HttpServletRequest,
        response: HttpServletResponse,
        operator: LoggedInOperator,
    )

    fun current(request: HttpServletRequest): LoggedInOperator?

    /**
     * Keeps the session of the request alive after [endedAt] ended every session of its operator: it moves to a new id and counts
     * from after that moment, while its login time, which a fresh login is measured by, and its absolute end stay. One that another
     * request dropped meanwhile stays dropped.
     */
    fun continueAfter(
        request: HttpServletRequest,
        response: HttpServletResponse,
        endedAt: Instant,
    )

    fun end(
        request: HttpServletRequest,
        response: HttpServletResponse,
    )
}

class PasskeyLoginBody(
    val credentialId: String,
    val userHandle: String? = null,
    val authenticatorData: String,
    val clientDataJson: String,
    val signature: String,
)

/** Not a data class: `toString` must not print the token. */
class EnrolmentOptionsBody(
    val token: String,
)

/** Not a data class: `toString` must not print the token. */
class EnrolmentBody(
    val token: String,
    val attestationObject: String,
    val clientDataJson: String,
    val label: String? = null,
)

data class LoginOptionsResponse(
    val challenge: String,
    val rpId: String,
    val userVerification: String,
)

data class EnrolmentOptionsResponse(
    val challenge: String,
    val rpId: String,
    val userHandle: String,
    val name: String,
    val displayName: String,
    val algorithms: List<Long>,
    val excludeCredentials: List<String>,
    val residentKey: String,
    val userVerification: String,
    val attestation: String,
)

/** [end] is exclusive, `24:00` for midnight. [nextOpening] is null while the window is open. */
data class WorkingHoursResponse(
    val zone: String,
    val start: String,
    val end: String,
    val days: List<String>,
    val openNow: Boolean,
    val nextOpening: Instant?,
)

data class SessionResponse(
    val id: UUID,
    val displayName: String,
    val workingHours: WorkingHoursResponse,
)

internal fun encoded(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

internal fun decoded(value: String): ByteArray =
    try {
        Base64.getUrlDecoder().decode(value)
    } catch (_: IllegalArgumentException) {
        throw ResponseStatusException(HttpStatus.BAD_REQUEST)
    }

private val random = SecureRandom()

/** A challenge that is missing or spent is replaced by a fresh one nobody signed, so the passkey is refused like any other. */
internal fun OperatorSessions.challenge(http: HttpServletRequest): ByteArray =
    takeChallenge(http) ?: ByteArray(UNSIGNED_CHALLENGE_BYTES).also(random::nextBytes)

internal fun OperatorRegistrationOptions.response(rpId: String) =
    EnrolmentOptionsResponse(
        encoded(challenge),
        rpId,
        encoded(userHandle),
        name,
        displayName,
        algorithms,
        excludeCredentials.map(::encoded),
        RESIDENT_KEY,
        USER_VERIFICATION,
        ATTESTATION,
    )

private fun WorkingHours.response(now: Instant): WorkingHoursResponse {
    val next = nextOpening(now)
    return WorkingHoursResponse(zone.id, startText, endText, days.map(WorkingHours::code), next == null, next)
}

/**
 * Login, enrolment and logout need no session, and the options of a login or an enrolment open one to keep the challenge in. The
 * relying party is the host the request came to, which `OpsHostFilter` has already held to the host of `ops`.
 */
@RestController
@RequestMapping("/api")
class SessionOpsController(
    private val commands: CommandBus,
    private val sessions: OperatorSessions,
    private val hours: WorkingHours,
    private val clock: Clock,
) {
    /** No `allowCredentials`: passkeys are discoverable, and listing them would tell who is an operator. */
    @PostMapping("/session/options")
    fun loginOptions(http: HttpServletRequest): LoginOptionsResponse {
        val challenge = commands.dispatch(BeginOperatorLogin())
        sessions.keepChallenge(http, challenge)
        return LoginOptionsResponse(encoded(challenge), http.serverName, USER_VERIFICATION)
    }

    @PostMapping("/session")
    fun login(
        @RequestBody body: PasskeyLoginBody,
        http: HttpServletRequest,
        response: HttpServletResponse,
    ): SessionResponse {
        val assertion =
            OperatorAssertion(
                decoded(body.credentialId),
                body.userHandle?.let(::decoded),
                decoded(body.authenticatorData),
                decoded(body.clientDataJson),
                decoded(body.signature),
            )
        val operator = commands.dispatch(FinishOperatorLogin(assertion, sessions.challenge(http), http.serverName))
        sessions.start(http, response, operator)
        return response(operator)
    }

    @GetMapping("/session")
    fun session(http: HttpServletRequest): SessionResponse =
        sessions.current(http)?.let(::response) ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED)

    /** Answers the same without a session, so a client can always leave. */
    @DeleteMapping("/session")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(
        http: HttpServletRequest,
        response: HttpServletResponse,
    ) = sessions.end(http, response)

    private fun response(operator: LoggedInOperator) = SessionResponse(operator.id, operator.displayName, hours.response(clock.instant()))

    @PostMapping("/enrolment/options")
    fun enrolmentOptions(
        @RequestBody body: EnrolmentOptionsBody,
        http: HttpServletRequest,
    ): EnrolmentOptionsResponse {
        val options = commands.dispatch(BeginOperatorEnrolment(body.token))
        sessions.keepChallenge(http, options.challenge)
        return options.response(http.serverName)
    }

    /** Opens no session: the operator logs in with the new passkey next. */
    @PostMapping("/enrolment")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun enrol(
        @RequestBody body: EnrolmentBody,
        http: HttpServletRequest,
    ) {
        val attestation = OperatorAttestation(decoded(body.attestationObject), decoded(body.clientDataJson))
        commands.dispatch(FinishOperatorEnrolment(body.token, attestation, sessions.challenge(http), http.serverName, body.label))
    }
}
