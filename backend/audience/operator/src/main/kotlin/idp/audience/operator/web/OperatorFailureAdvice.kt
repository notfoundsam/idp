package idp.audience.operator.web

import idp.audience.operator.application.OutsideWorkingHours
import idp.operators.application.ApproverCapReached
import idp.operators.application.ApproverCooldown
import idp.operators.application.ApproverRequired
import idp.operators.application.OperatorEmailDomainRefused
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** Refusals the operator UI tells apart by their body. Ahead of the bus's advice, which answers a broken rule with its status alone. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class OperatorFailureAdvice {
    @ExceptionHandler
    fun emailDomain(failure: OperatorEmailDomainRefused): ResponseEntity<Map<String, String>> =
        ResponseEntity.unprocessableEntity().body(mapOf("error" to "operator_email_domain"))

    @ExceptionHandler
    fun approverRequired(failure: ApproverRequired): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("error" to "approver_required"))

    @ExceptionHandler
    fun outsideWorkingHours(failure: OutsideWorkingHours): ResponseEntity<Map<String, String>> =
        ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(mapOf("error" to "outside_working_hours", "nextOpening" to failure.nextOpening.toString()))

    @ExceptionHandler
    fun approverCapReached(failure: ApproverCapReached): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("error" to "approver_cap_reached"))

    @ExceptionHandler
    fun approverCooldown(failure: ApproverCooldown): ResponseEntity<Map<String, String>> =
        ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(mapOf("error" to "approver_cooldown", "earliest" to failure.earliest.toString()))
}
