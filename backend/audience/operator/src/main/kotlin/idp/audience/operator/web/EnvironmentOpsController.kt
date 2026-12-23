package idp.audience.operator.web

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class EnvironmentResponse(
    val label: String,
)

/** Open without a session, so the banner names the environment on the login page too. It says nothing a host name does not. */
@RestController
@RequestMapping("/api")
class EnvironmentOpsController(
    private val label: String,
) {
    @GetMapping("/environment")
    fun environment() = EnvironmentResponse(label)
}
