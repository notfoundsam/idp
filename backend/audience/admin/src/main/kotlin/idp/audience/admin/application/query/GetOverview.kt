package idp.audience.admin.application.query

import idp.audit.application.AuditEntryView
import idp.audit.application.AuditFilter
import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.identity.application.ActivationLinkState
import idp.identity.application.DirectoryTokenService
import idp.identity.application.DirectoryTokenView
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.identity.application.PeopleFilter
import idp.outbound.application.OutboundService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.security.UserStatus
import java.util.UUID

private const val EVENTS = 5

/** What people do every day or a job does by itself, which would push the changes of the organisation off the page. */
private val ROUTINE =
    setOf(
        "users.listed",
        "user.invitation_issued",
        "user.invitation_accepted",
        "user_import.uploaded",
        "provisioning.sync_requested",
        "provisioning.account_created",
        "provisioning.account_linked",
        "provisioning.account_activated",
        "provisioning.account_deactivated",
        "provisioning.account_deleted",
    )

private val NOTABLE: Set<String> =
    setOf(JournalKind.USERS, JournalKind.GROUPS, JournalKind.SERVICES, JournalKind.DIRECTORY, JournalKind.ORGANISATION)
        .flatMap { it.actions }
        .toSet() - ROUTINE + setOf("login.pressure", "session.revoked_for_tenant", "user.mfa_reset")

/** [awaitingLink] are the invited users whom no mail reaches and who hold no link yet. Not a data class: [names] and [failingServices] name people and services. */
class Overview(
    val users: Map<UserStatus, Long>,
    val awaitingLink: Int,
    val activeAdmins: Int,
    val groups: Int,
    val services: Int,
    val accessGiven: Boolean,
    val expiringTokens: List<DirectoryTokenView>,
    val failingServices: Map<UUID, String>,
    val rotationStarted: Boolean,
    val events: List<AuditEntryView>,
    val names: Map<UUID, String>,
)

class GetOverview : Query<Overview>

/** What an admin sees first: what needs them, how big the organisation is and what changed in it last. */
class GetOverviewHandler(
    private val identity: IdentityService,
    private val groups: GroupService,
    private val federation: FederationService,
    private val outbound: OutboundService,
    private val tokens: DirectoryTokenService,
    private val audit: AuditService,
    private val journalNames: JournalNames,
) : MessageHandler<GetOverview, Overview> {
    override val messageType = GetOverview::class

    override fun handle(message: GetOverview): Overview {
        val services = federation.serviceProviders()
        val failing = outbound.failing().toSet()
        val events = audit.read(EVENTS, filter = AuditFilter(actions = NOTABLE))
        return Overview(
            identity.countByStatus(),
            identity.countPeople(PeopleFilter(activationLink = ActivationLinkState.MISSING)),
            identity.activeAdmins().size,
            groups.count(),
            services.size,
            federation.anyAccess(),
            tokens.expiring(),
            services.filter { it.id in failing }.associate { it.id to it.name },
            federation.signingKeys().any { it.next },
            events,
            journalNames.of(events),
        )
    }
}
