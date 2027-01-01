package idp.audience.admin.web

import idp.audience.admin.application.query.GetOverview
import idp.audience.admin.application.query.Overview
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.security.UserStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class ExpiringTokenResponse(
    val id: UUID,
    val name: String,
    val expiresAt: Instant,
)

data class FailingServiceResponse(
    val id: UUID,
    val name: String,
)

/** Not a data class: `toString` must not print the emails in [names]. */
class OverviewResponse(
    val users: Map<UserStatus, Long>,
    val awaitingLink: Int,
    val activeAdmins: Int,
    val groups: Int,
    val serviceProviders: Int,
    val accessGiven: Boolean,
    val expiringTokens: List<ExpiringTokenResponse>,
    val failingServices: List<FailingServiceResponse>,
    val rotationStarted: Boolean,
    val events: List<AuditEntryResponse>,
    val names: Map<UUID, String>,
)

private fun Overview.response() =
    OverviewResponse(
        users,
        awaitingLink,
        activeAdmins,
        groups,
        services,
        accessGiven,
        expiringTokens.map { ExpiringTokenResponse(it.id, it.name, it.expiresAt) },
        failingServices.map { (id, name) -> FailingServiceResponse(id, name) },
        rotationStarted,
        events.map { it.recordResponse(names) },
        names,
    )

@RestController
@RequestMapping("/api/admin/overview")
class AdminOverviewController(
    private val queries: QueryBus,
) {
    @GetMapping
    fun overview(): OverviewResponse = queries.ask(GetOverview()).response()
}
