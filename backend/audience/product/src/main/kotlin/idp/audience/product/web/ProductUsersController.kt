package idp.audience.product.web

import idp.audience.product.application.command.EnsureProductUser
import idp.audience.product.application.command.RemoveProductUser
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.security.UserStatus
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** Not a data class: `toString` must not print a login or the name. */
class ProductUserRequest(
    val email: String? = null,
    val username: String? = null,
    val name: String? = null,
)

data class ProductUserResponse(
    val subject: String,
    val status: UserStatus,
)

@RestController
@RequestMapping("/api/product/users")
class ProductUsersController(
    private val commands: CommandBus,
) {
    /** The login travels in the body, so it stays out of URLs and access logs. */
    @PutMapping
    fun ensure(
        @RequestBody request: ProductUserRequest,
    ): ResponseEntity<ProductUserResponse> {
        val user = commands.dispatch(EnsureProductUser(request.email, request.username, request.name))
        return ResponseEntity
            .status(if (user.created) HttpStatus.CREATED else HttpStatus.OK)
            .body(ProductUserResponse(user.subject, user.status))
    }

    @DeleteMapping("/{subject}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(
        @PathVariable subject: String,
    ) = commands.dispatch(RemoveProductUser(subject))
}
