package idp.sharedkernel.web

import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.Expired
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.FeatureRequiredException
import idp.sharedkernel.security.ReauthenticationRequiredException
import idp.sharedkernel.tenant.UserLimitReached
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.TooManyRequestsException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.sql.SQLException

private const val MILLIS_PER_SECOND = 1000L

/**
 * A deadlock and a serialization failure: Postgres rolled the failed transaction back whole, and the client may try again. What an
 * earlier transaction of the same request committed stays, as it would with a 500.
 */
private val RETRYABLE_STATES = setOf("40P01", "40001")

private val log = LoggerFactory.getLogger(BusExceptionAdvice::class.java)

@RestControllerAdvice
class BusExceptionAdvice {
    /** A body only from the budget of unknown devices, so the login page can tell a new device to use one it logged in from before. */
    @ExceptionHandler
    fun tooManyRequests(failure: TooManyRequestsException): ResponseEntity<Map<String, String>> {
        val refusal = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, secondsUp(failure).toString())
        return if (failure.budget == ThrottleBudget.UNKNOWN) refusal.body(mapOf("error" to "new_device_limited")) else refusal.build()
    }

    @ExceptionHandler
    fun accessDenied(failure: AccessDeniedException): ResponseEntity<Void> =
        ResponseEntity.status(if (failure.authenticated) HttpStatus.FORBIDDEN else HttpStatus.UNAUTHORIZED).build()

    /** A refusal with a body: 403 alone cannot tell a client that logging in again would help. */
    @ExceptionHandler
    fun reauthenticationRequired(failure: ReauthenticationRequiredException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("error" to "reauthentication_required"))

    /** Names the feature, so the console can tell a plan limit from a missing role. */
    @ExceptionHandler
    fun featureRequired(failure: FeatureRequiredException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("error" to "feature_required", "feature" to failure.feature.name))

    /** A body of its own, so the console can tell the plan's limit from a user that changed meanwhile. */
    @ExceptionHandler
    fun userLimitReached(failure: UserLimitReached): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("error" to "user_limit_reached"))

    @ExceptionHandler
    fun notFound(failure: NotFound): ResponseEntity<Void> = ResponseEntity.notFound().build()

    @ExceptionHandler
    fun versionConflict(failure: VersionConflictException): ResponseEntity<Void> = ResponseEntity.status(HttpStatus.CONFLICT).build()

    @ExceptionHandler
    fun conflict(failure: Conflict): ResponseEntity<Void> = ResponseEntity.status(HttpStatus.CONFLICT).build()

    /** Logged with its state alone, as exception texts can carry personal data. Any other failure of the database goes on to the 500. */
    @ExceptionHandler(org.jooq.exception.DataAccessException::class, org.springframework.dao.DataAccessException::class)
    fun rolledBack(failure: RuntimeException): ResponseEntity<Void> {
        val states = generateSequence<Throwable>(failure) { it.cause }.filterIsInstance<SQLException>().map { it.sqlState }
        val state = states.firstOrNull { it in RETRYABLE_STATES } ?: throw failure
        log.warn("event=transaction_rolled_back state={}", state)
        return ResponseEntity.status(HttpStatus.CONFLICT).build()
    }

    @ExceptionHandler
    fun expired(failure: Expired): ResponseEntity<Void> = ResponseEntity.status(HttpStatus.GONE).build()

    /** Status alone: exception texts can carry personal data. */
    @ExceptionHandler
    fun domainRule(failure: DomainRuleViolation): ResponseEntity<Void> = ResponseEntity.unprocessableEntity().build()

    private fun secondsUp(failure: TooManyRequestsException): Long =
        maxOf(1, (failure.retryAfter.toMillis() + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND)
}
