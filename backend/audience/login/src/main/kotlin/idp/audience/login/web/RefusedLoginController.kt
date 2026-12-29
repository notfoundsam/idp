package idp.audience.login.web

import idp.audience.login.application.query.GetRefusedLogin
import idp.sharedkernel.bus.QueryBus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Not a data class: `toString` must not print the email. */
class RefusedLoginResponse(
    val application: String,
    val applicationUrl: String,
    val email: String,
)

@RestController
class RefusedLoginController(
    private val queries: QueryBus,
) {
    @GetMapping("/api/refused-logins/{id}")
    fun refused(
        @PathVariable id: UUID,
    ): RefusedLoginResponse {
        val refused = queries.ask(GetRefusedLogin(id))
        return RefusedLoginResponse(refused.application, refused.applicationUrl, refused.email)
    }
}
