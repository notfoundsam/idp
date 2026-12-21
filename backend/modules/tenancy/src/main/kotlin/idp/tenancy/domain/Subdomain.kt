package idp.tenancy.domain

import idp.sharedkernel.domain.DomainRuleViolation
import java.security.SecureRandom

private val DNS_LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
private const val SERVICE_TENANT = "ops-sso"
private const val OPS = "ops"
private val RESERVED = setOf(OPS, SERVICE_TENANT, "platform", "api", "www")

// Punycode would let a subdomain look like another customer's name in the browser.
private const val PUNYCODE_PREFIX = "xn--"

private val CHOSEN = Regex("[a-z][a-z0-9-]{1,28}[a-z0-9]")

// Names a customer would take for the platform's own.
private val RESERVED_CHOSEN =
    RESERVED +
        setOf(
            "admin",
            "login",
            "auth",
            "sso",
            "account",
            "console",
            "mail",
            "smtp",
            "support",
            "help",
            "status",
            "billing",
            "security",
            "static",
            "cdn",
            "assets",
            "docs",
            "idp",
            "saml",
            "scim",
            "oauth",
            "dev",
            "test",
            "staging",
            "demo",
        )

// Without `l` and `o`, which read as `1` and `0`.
private const val GENERATED_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
private const val GENERATED_PREFIX = "t-"
private const val GENERATED_LENGTH = 8

class InvalidSubdomain(
    value: String,
) : DomainRuleViolation("'$value' cannot be a subdomain")

class SubdomainTaken(
    value: String,
) : DomainRuleViolation("Subdomain '$value' is taken")

internal class Subdomain private constructor(
    val value: String,
) {
    fun host(baseDomain: String) = "$value.$baseDomain"

    companion object {
        fun of(value: String): Subdomain {
            val valid = DNS_LABEL.matches(value) && !value.startsWith(PUNYCODE_PREFIX) && value !in RESERVED
            if (!valid) throw InvalidSubdomain(value)
            return Subdomain(value)
        }

        /** One an operator picks for a tenant with `CUSTOM_SUBDOMAIN`. No `--` keeps out punycode, and no `t-` keeps out generated ones. */
        fun chosen(value: String): Subdomain {
            val valid =
                CHOSEN.matches(value) && "--" !in value && !value.startsWith(GENERATED_PREFIX) && value !in RESERVED_CHOSEN
            if (!valid) throw InvalidSubdomain(value)
            return Subdomain(value)
        }

        /** The address of a tenant without `CUSTOM_SUBDOMAIN`. It may be taken already, so the caller retries. */
        fun generated(random: SecureRandom) =
            Subdomain(
                GENERATED_PREFIX +
                    String(CharArray(GENERATED_LENGTH) { GENERATED_ALPHABET[random.nextInt(GENERATED_ALPHABET.length)] }),
            )

        fun serviceTenant() = Subdomain(SERVICE_TENANT)

        /** The host of `ops` itself, which no tenant may take. */
        fun ops() = Subdomain(OPS)

        fun stored(value: String) = Subdomain(value)
    }
}
