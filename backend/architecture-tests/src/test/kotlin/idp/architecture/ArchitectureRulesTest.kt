package idp.architecture

import com.tngtech.archunit.core.importer.ClassFileImporter
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

class ArchitectureRulesTest :
    FunSpec({
        val code = ClassFileImporter().importPackages("idp")
        val fixtures = ClassFileImporter().importPackages("archfixtures")

        ArchitectureRules.all.forEach { (name, rule) ->
            test("$name holds for the code") {
                rule("idp").check(code)
            }

            test("$name catches its fixture") {
                val failure = shouldThrow<AssertionError> { rule("archfixtures.$name").check(fixtures) }
                failure.message shouldContain "archfixtures.$name"
                failure.message shouldContain "Violation"
            }
        }

        test("every command that may take an old login still exists and asks for no fresh one, so the list names no command of the past") {
            val stale =
                ArchitectureRules.withoutFreshAuthentication.keys.filterNot {
                    code.contain("idp.$it") && !code.get("idp.$it").isAssignableTo(RequiresFreshAuthentication::class.java)
                }

            stale.shouldBeEmpty()
        }

        test("every free admin message still exists and carries no feature, so the list names no message of the past") {
            val stale =
                ArchitectureRules.freeAdminMessages.keys.filterNot {
                    code.contain("idp.$it") && !code.get("idp.$it").isAnnotatedWith(RequiresFeature::class.java)
                }

            stale.shouldBeEmpty()
        }

        test("every command of the working hours and every command of any hour still exists, and none is in both lists") {
            val listed = ArchitectureRules.workingHoursCommands + ArchitectureRules.anyHourOperatorCommands.keys

            listed.filterNot { code.contain("idp.$it") }.shouldBeEmpty()
            ArchitectureRules.workingHoursCommands.intersect(ArchitectureRules.anyHourOperatorCommands.keys).shouldBeEmpty()
        }

        test("a late check of the working hours, one for a command of any hour and one for a query are caught, a first check passes") {
            val failure =
                shouldThrow<AssertionError> {
                    ArchitectureRules.all.getValue("workinghours")("archfixtures.workinghours").check(fixtures)
                }
            listOf(
                "Violation needs a place in workingHoursCommands",
                "SubmitTenantRequestHandler must call ensureOpen first",
                "RejectRequestHandler checks the working hours",
                "GetRequestHandler answers a query",
            ).forEach { failure.message shouldContain it }
            failure.message shouldNotContain "ApproveRequestHandler"
        }

        test("the product and scim audiences stay out of ops and take nothing from another audience") {
            listOf("deployableaudiences", "audienceisolation").forEach { name ->
                val failure = shouldThrow<AssertionError> { ArchitectureRules.all.getValue(name)("archfixtures.$name").check(fixtures) }
                failure.message shouldContain "ProductViolation"
                failure.message shouldContain "ScimViolation"
            }
        }

        test("an admin message with a feature passes without a place in the list") {
            val failure =
                shouldThrow<AssertionError> {
                    ArchitectureRules.all.getValue("adminfeatures")("archfixtures.adminfeatures").check(fixtures)
                }
            failure.message shouldNotContain "Paid"
        }

        test("the SAML adapter is the only allowed controller in a context") {
            val failure =
                shouldThrow<AssertionError> {
                    ArchitectureRules.all.getValue("nocontrollers")("archfixtures.nocontrollers").check(fixtures)
                }
            failure.message shouldNotContain "SsoEndpoint"
        }

        test("a context type is caught as a response, inside a generic one, in a field of a response and as a request") {
            val failure =
                shouldThrow<AssertionError> {
                    ArchitectureRules.all.getValue("audienceresponses")("archfixtures.audienceresponses").check(fixtures)
                }
            listOf("Violation.user()", "Violation.users()", "Violation.wrapped()", "Violation.save(").forEach {
                failure.message shouldContain it
            }
            failure.message shouldNotContain "Violation.allowed()"
        }

        test("app may wire the SAML adapter and nothing else inside a context, and nobody else may") {
            val failure =
                shouldThrow<AssertionError> {
                    ArchitectureRules.all.getValue("contextapi")("archfixtures.contextapi").check(fixtures)
                }
            failure.message shouldNotContain "SamlWiring"
            failure.message shouldContain "archfixtures.contextapi.app.Violation"
            failure.message shouldContain "archfixtures.contextapi.audience.admin.SamlViolation"
        }
    })
