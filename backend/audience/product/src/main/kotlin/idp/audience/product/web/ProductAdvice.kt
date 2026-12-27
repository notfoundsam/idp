package idp.audience.product.web

import idp.audience.product.application.ProductNotEnabled
import idp.audience.product.application.ProductNotReady
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** `worker` brings a product within seconds, and a conflict waits for an admin, so there is no use in asking more often. */
private const val RETRY_AFTER_SECONDS = "30"

@RestControllerAdvice(assignableTypes = [ProductUsersController::class])
class ProductAdvice {
    @ExceptionHandler
    fun notEnabled(failure: ProductNotEnabled): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("error" to "product_not_enabled"))

    @ExceptionHandler
    fun notReady(failure: ProductNotReady): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS).build()
}
