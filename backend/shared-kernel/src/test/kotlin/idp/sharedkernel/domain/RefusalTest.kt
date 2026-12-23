package idp.sharedkernel.domain

import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.security.AccessDeniedException
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class RefusalTest :
    FunSpec({
        test("a broken rule, a missing row, a lost race and a denied access are refusals") {
            listOf(
                DomainRuleViolation("rule"),
                Conflict("moved on"),
                NotFound("missing"),
                VersionConflictException("platform.tenants", "row", 1),
                AccessDeniedException(authenticated = true),
            ).map { it.isRefusal() } shouldBe List(5) { true }
        }

        test("any other failure is not") {
            listOf(IllegalStateException("bug"), RuntimeException("down")).map { it.isRefusal() } shouldBe listOf(false, false)
        }
    })
