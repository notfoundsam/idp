package idp.app.admin

import idp.audience.admin.application.query.salesContactOf
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class SalesContactTest :
    FunSpec({
        test("a blank value means no contact") {
            listOf("", "   ", "\t").forEach { withClue("'$it'") { salesContactOf(it).shouldBeNull() } }
        }

        test("an https or mailto link is kept as written") {
            listOf(
                "https://example.com/sales",
                "https://example.com/contact?topic=hub#form",
                "mailto:sales@example.com",
                "mailto:sales@example.com?subject=Hub",
            ).forEach { withClue(it) { salesContactOf(it) shouldBe it } }
        }

        test("any other value stops the start and names the property and the value") {
            listOf(
                "http://example.com/sales",
                "javascript:alert(1)",
                "JAVASCRIPT:alert(1)",
                "data:text/html,<script>alert(1)</script>",
                "HTTPS://example.com",
                "https:example.com",
                "https://",
                "mailto:",
                "mailto: ",
                "sales@example.com",
                "example.com/sales",
                "//example.com/sales",
                " https://example.com",
                "not a link",
            ).forEach { value ->
                withClue(value) {
                    val refusal = shouldThrow<IllegalArgumentException> { salesContactOf(value) }
                    refusal.message shouldContain "idp.sales-contact"
                    refusal.message shouldContain value
                }
            }
        }
    })
