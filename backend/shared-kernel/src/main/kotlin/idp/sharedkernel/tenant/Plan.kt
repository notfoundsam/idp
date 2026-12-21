package idp.sharedkernel.tenant

import idp.sharedkernel.domain.Conflict
import org.slf4j.LoggerFactory
import java.util.UUID

private val log = LoggerFactory.getLogger(Entitlements::class.java)

enum class Feature {
    CONSOLE_USERS,
    CUSTOM_POLICY,
    CUSTOM_APPS,
    GROUPS,
    OUTBOUND_SCIM,
    DIRECTORY_IMPORT,
    CUSTOM_SUBDOMAIN,
}

enum class Limit {
    MAX_USERS,
}

/** Lives here because the shared web layer answers for it, and every context that creates users throws it. */
class UserLimitReached : Conflict("The tenant has reached its user limit")

/** A limit a plan leaves out is unlimited. */
enum class Plan(
    val features: Set<Feature>,
    val limits: Map<Limit, Long>,
) {
    FREE(emptySet(), mapOf(Limit.MAX_USERS to 100)),
    HUB(Feature.entries.toSet(), emptyMap()),
}

/** Grants only add to the plan, and an override replaces the plan's limit, whether higher or lower. */
data class Entitlements(
    val plan: Plan,
    val grants: Set<Feature> = emptySet(),
    val overrides: Map<Limit, Long> = emptyMap(),
) {
    fun has(feature: Feature): Boolean = feature in plan.features || feature in grants

    /** Null when unlimited. */
    fun limit(limit: Limit): Long? = overrides[limit] ?: plan.limits[limit]

    /** Every feature the tenant has, in the order of [Feature]. */
    val features: List<Feature> get() = Feature.entries.filter(::has)

    /** Every limit, null when unlimited. */
    val limits: Map<Limit, Long?> get() = Limit.entries.associateWith(::limit)

    companion object {
        val DEFAULT = Entitlements(Plan.FREE)

        /** A name written by a newer release is ignored, so a rollback keeps serving the tenant. An unknown plan falls back to the default. */
        fun stored(
            tenantId: UUID,
            plan: String,
            grants: Collection<String>,
            overrides: Map<String, Long>,
        ): Entitlements =
            Entitlements(
                known<Plan>(tenantId, "plan", plan) ?: DEFAULT.plan,
                grants.mapNotNull { known<Feature>(tenantId, "feature", it) }.toSet(),
                overrides.mapNotNull { (name, value) -> known<Limit>(tenantId, "limit", name)?.let { it to value } }.toMap(),
            )

        private inline fun <reified E : Enum<E>> known(
            tenantId: UUID,
            kind: String,
            name: String,
        ): E? =
            enumValues<E>().firstOrNull { it.name == name }.also {
                if (it == null) log.warn("Tenant {} has an unknown {} '{}', ignored", tenantId, kind, name)
            }
    }
}
