package idp.audience.operator.web

import idp.operators.application.OperatorEmailDomainRefused
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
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
}
