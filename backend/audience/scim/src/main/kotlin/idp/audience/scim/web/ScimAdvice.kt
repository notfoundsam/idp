package idp.audience.scim.web

import idp.identity.application.AdminLoginFixed
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.tenant.UserLimitReached
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

/**
 * The refusals of the bus in the words of RFC 7644, which a directory shows to its admin. The details name the rule and never the value.
 * Ahead of the advice of the bus. What it does not name, such as too many requests, that one answers.
 */
@RestControllerAdvice(assignableTypes = [ScimController::class])
@Order(Ordered.HIGHEST_PRECEDENCE)
class ScimAdvice {
    @ExceptionHandler
    fun problem(failure: ScimProblem) = refusal(HttpStatus.BAD_REQUEST, failure.type.detail, failure.type.wire)

    @ExceptionHandler
    fun unreadable(failure: HttpMessageNotReadableException) =
        refusal(HttpStatus.BAD_REQUEST, ScimProblem.Type.INVALID_SYNTAX.detail, ScimProblem.Type.INVALID_SYNTAX.wire)

    /** An ID that is no UUID is the ID of nobody. A number that is none is a mistake. */
    @ExceptionHandler
    fun mistyped(failure: MethodArgumentTypeMismatchException) =
        if (failure.name == "id") {
            refusal(HttpStatus.NOT_FOUND, "No such resource")
        } else {
            refusal(HttpStatus.BAD_REQUEST, ScimProblem.Type.INVALID_VALUE.detail, ScimProblem.Type.INVALID_VALUE.wire)
        }

    @ExceptionHandler
    fun notFound(failure: NotFound) = refusal(HttpStatus.NOT_FOUND, "No such resource")

    @ExceptionHandler
    fun userLimit(failure: UserLimitReached) = refusal(HttpStatus.FORBIDDEN, "The plan of the tenant holds no more users")

    @ExceptionHandler
    fun conflict(failure: Conflict) =
        refusal(HttpStatus.CONFLICT, "The tenant already has a resource with this userName, displayName or externalId", "uniqueness")

    @ExceptionHandler
    fun meanwhile(failure: VersionConflictException) = refusal(HttpStatus.CONFLICT, "The resource changed meanwhile, repeat the call")

    @ExceptionHandler
    fun adminLogin(failure: AdminLoginFixed) =
        refusal(HttpStatus.BAD_REQUEST, "The user is an admin of the tenant, whose userName stays as it is", "mutability")

    @ExceptionHandler
    fun domainRule(failure: DomainRuleViolation) =
        refusal(
            HttpStatus.BAD_REQUEST,
            "A value breaks a rule: userName has to be an email address or a username of letters, digits, dots, hyphens and underscores, members have to be users, and the last admin of the tenant stays",
            ScimProblem.Type.INVALID_VALUE.wire,
        )

    private fun refusal(
        status: HttpStatus,
        detail: String,
        type: String? = null,
    ): ResponseEntity<ScimBody> =
        ResponseEntity.status(status).contentType(MediaType.parseMediaType(SCIM_JSON)).body(scimError(status.value(), detail, type))
}
