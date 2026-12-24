package idp.operators.application

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class OperatorEmailDomainsTest :
    FunSpec({
        test("the setting is trimmed and lowercased") {
            val domains = OperatorEmailDomains(listOf(" OPS.Test ", "corp.example"))

            shouldNotThrowAny { domains.ensureAllows("ada@ops.test") }
            shouldNotThrowAny { domains.ensureAllows("Ada@Corp.Example") }
            shouldThrow<OperatorEmailDomainRefused> { domains.ensureAllows("ada@sub.ops.test") }
        }

        test("the setting needs at least one domain") {
            shouldThrow<IllegalArgumentException> { OperatorEmailDomains(emptyList()) }.message shouldBe
                "idp.ops.operator-email-domains must name at least one domain"
        }

        listOf(
            "an empty entry" to listOf("ops.test", " "),
            "an address" to listOf("admin@ops.test"),
            "a wildcard" to listOf("*.ops.test"),
            "a leading dot" to listOf(".ops.test"),
        ).forEach { (case, setting) ->
            test("the setting is refused with $case") {
                shouldThrow<IllegalArgumentException> { OperatorEmailDomains(setting) }.message shouldBe
                    "idp.ops.operator-email-domains must hold domain names alone"
            }
        }

        test("a refusal names no address") {
            shouldThrow<OperatorEmailDomainRefused> {
                OperatorEmailDomains(
                    listOf("ops.test"),
                ).ensureAllows("ada@other.test")
            }.message shouldBe
                "An operator's email must be in one of the corporate domains"
        }
    })
