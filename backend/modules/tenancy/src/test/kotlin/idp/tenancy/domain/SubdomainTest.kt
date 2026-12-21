package idp.tenancy.domain

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import java.security.SecureRandom

private val RESERVED =
    listOf(
        "ops",
        "ops-sso",
        "platform",
        "api",
        "www",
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

private const val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"

class SubdomainTest :
    FunSpec({
        context("of") {
            listOf("acme", "a", "a1", "acme-corp", "1acme", "t-acme", "a--b", "a".repeat(63)).forEach { value ->
                test("'$value' is valid") {
                    Subdomain.of(value).value shouldBe value
                }
            }

            listOf(
                "",
                "-acme",
                "acme-",
                "Acme",
                "ac me",
                "acme.evil",
                "acme_corp",
                "ácme",
                "acme\n",
                "xn--80ak6aa92e",
                "a".repeat(64),
            ).forEach { value ->
                test("'${value.replace("\n", "\\n")}' is invalid") {
                    shouldThrow<InvalidSubdomain> { Subdomain.of(value) }
                }
            }

            listOf("ops", "ops-sso", "platform", "api", "www").forEach { value ->
                test("'$value' is reserved") {
                    shouldThrow<InvalidSubdomain> { Subdomain.of(value) }
                }
            }

            listOf("admin", "login", "demo").forEach { value ->
                test("'$value' is still free, as before chosen names") {
                    Subdomain.of(value).value shouldBe value
                }
            }
        }

        context("chosen") {
            listOf(
                "abc" to "the shortest",
                "a".repeat(30) to "the longest",
                "acme-corp" to "a hyphen inside",
                "acme1" to "a trailing digit",
                "a1b2" to "digits inside",
                "a-b-c" to "single hyphens",
                "ta-acme" to "a `t` without a hyphen after it",
                "tacme" to "a leading `t`",
                "apis" to "a reserved name as a prefix",
            ).forEach { (value, why) ->
                test("'$value' is accepted: $why") {
                    Subdomain.chosen(value).value shouldBe value
                }
            }

            listOf(
                "ab" to "2 chars",
                "a".repeat(31) to "31 chars",
                "" to "empty",
                "1acme" to "a leading digit",
                "-acme" to "a leading hyphen",
                "acme-" to "a trailing hyphen",
                "Acme" to "uppercase",
                "ACME" to "all uppercase",
                "a--b" to "a double hyphen",
                "acme--corp" to "a double hyphen inside",
                "xn--80ak6aa92e" to "punycode",
                "t-x" to "the prefix of a generated name",
                "t-acme" to "the prefix of a generated name, longer",
                "acme.evil" to "a dot",
                "acme_corp" to "an underscore",
                "ac me" to "a space",
                "ácme" to "a non-ASCII letter",
                "acme\n" to "a newline",
            ).forEach { (value, why) ->
                test("'${value.replace("\n", "\\n")}' is refused: $why") {
                    shouldThrow<InvalidSubdomain> { Subdomain.chosen(value) }
                }
            }

            RESERVED.forEach { value ->
                test("'$value' is reserved") {
                    shouldThrow<InvalidSubdomain> { Subdomain.chosen(value) }
                }
            }
        }

        context("generated") {
            test("is `t-` and 8 chars of the alphabet, which every draw covers in the end") {
                val random = SecureRandom()
                val drawn = List(1_000) { Subdomain.generated(random).value }

                drawn.forEach { it shouldMatch Regex("t-[$ALPHABET]{8}") }
                drawn.flatMap { it.drop(2).toList() }.toSet() shouldContainExactlyInAnyOrder ALPHABET.toList()
                drawn.toSet().size shouldBeGreaterThan 990
            }

            test("leaves out the letters that read as digits") {
                ALPHABET.toSet() shouldBe (('a'..'z') - setOf('l', 'o') + ('2'..'9')).toSet()
            }

            test("is a valid DNS label, which no operator can choose") {
                val generated = Subdomain.generated(SecureRandom()).value

                Subdomain.of(generated).value shouldBe generated
                shouldThrow<InvalidSubdomain> { Subdomain.chosen(generated) }
            }
        }

        test("only the service tenant takes a reserved name") {
            Subdomain.serviceTenant().value shouldBe "ops-sso"
        }

        test("the host is the subdomain under the base domain") {
            Subdomain.of("acme").host("idp.test") shouldBe "acme.idp.test"
        }
    })
