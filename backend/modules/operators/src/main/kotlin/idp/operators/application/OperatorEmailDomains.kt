package idp.operators.application

import idp.operators.domain.Operator
import idp.sharedkernel.domain.DomainRuleViolation
import java.util.Locale

private val DOMAIN = Regex("""[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*""")

class OperatorEmailDomainRefused : DomainRuleViolation("An operator's email must be in one of the corporate domains")

/**
 * The domains of `idp.ops.operator-email-domains`, so an enrolment link goes only to a mailbox the company controls. A malformed
 * address stays `InvalidOperator`.
 */
class OperatorEmailDomains(
    domains: Collection<String>,
) {
    private val domains = domains.map { it.trim().lowercase(Locale.ROOT) }.toSet()

    init {
        require(this.domains.isNotEmpty()) { "idp.ops.operator-email-domains must name at least one domain" }
        require(this.domains.all(DOMAIN::matches)) { "idp.ops.operator-email-domains must hold domain names alone" }
    }

    fun ensureAllows(email: String) {
        if (!Operator.emailIn(email, domains)) throw OperatorEmailDomainRefused()
    }
}
