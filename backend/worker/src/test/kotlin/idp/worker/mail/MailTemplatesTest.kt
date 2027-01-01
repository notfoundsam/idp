package idp.worker.mail

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

private const val LINK = "https://acme.idp.test/flow?token=secret"

/** Every variable any template asks for, each naming Acme. */
private val VARIABLES =
    mapOf(
        "tenant" to "Acme",
        "host" to "ops.acme.test",
        "link" to LINK,
        "headline" to "Acme changed",
        "kind" to "add Acme",
        "target" to "Acme",
        "author" to "Acme",
        "actor" to "Run by: Acme",
        "timing" to "Acme took effect.",
        "time" to "2026-12-24 10:00 UTC",
        "token" to "Entra ID of Acme",
        "day" to "2027-01-10",
        "limits" to "For now, checking passwords and codes is limited for new devices.",
        "attempts" to "12",
        "accounts" to "3",
        "service" to "Wiki of Acme",
        "product" to "Wiki of Acme",
        "tenants" to "12",
        "since" to "2026-12-24 10:00",
        "reason" to "it does not answer",
        "factor" to "A passkey",
    )

class MailTemplatesTest :
    FunSpec({
        val templates = MailTemplates()

        MailTemplate.entries.forEach { template ->
            test("$template fills every placeholder") {
                val mail = templates.render(template, VARIABLES)

                listOf(mail.subject, mail.text, mail.html).forEach {
                    it.lowercase() shouldContain "acme"
                    it shouldNotContain "{{"
                }
            }
        }

        listOf(
            MailTemplate.INVITATION,
            MailTemplate.PASSWORD_RESET,
            MailTemplate.EMAIL_CHANGE_CONFIRMATION,
            MailTemplate.FACTOR_ADDED,
            MailTemplate.PASSWORD_CHANGED,
            MailTemplate.MFA_RESET,
            MailTemplate.OPERATOR_ENROLMENT,
            MailTemplate.OPERATOR_ALERT,
            MailTemplate.LOGIN_PRESSURE,
            MailTemplate.PROVISIONING_BROKEN,
            MailTemplate.PRODUCT_OUTAGE,
        ).forEach { template ->
            test("$template carries the link in both bodies") {
                val mail = templates.render(template, VARIABLES)

                mail.text shouldContain LINK
                mail.html shouldContain """href="$LINK""""
            }
        }

        test("the HTML body escapes a value, the text body keeps it") {
            val mail =
                templates.render(
                    MailTemplate.EMAIL_CHANGED,
                    mapOf("tenant" to """<img src=x onerror="alert(1)">"""),
                )

            mail.html shouldNotContain "<img"
            mail.html shouldContain "&lt;img"
            mail.text shouldContain "<img"
        }

        test("a value is not expanded as a template") {
            val mail = templates.render(MailTemplate.INVITATION, mapOf("tenant" to "{{link}}", "link" to LINK))

            mail.subject shouldBe "You are invited to {{link}}"
        }

        test("a value cannot break out of its line") {
            val mail = templates.render(MailTemplate.EMAIL_CHANGED, mapOf("tenant" to "Acme\r\nBcc: mallory@evil.test"))

            mail.subject shouldBe "Your Acme Bcc: mallory@evil.test email was changed"
        }

        test("the operator enrolment names the host of ops and no tenant") {
            val mail = templates.render(MailTemplate.OPERATOR_ENROLMENT, mapOf("host" to "ops.idp.test", "link" to LINK))

            mail.subject shouldBe "Enrol your passkey for ops.idp.test"
            mail.text shouldContain "You are an operator of ops.idp.test."
        }

        test("the login pressure tells the counts and what is limited") {
            val mail = templates.render(MailTemplate.LOGIN_PRESSURE, VARIABLES)

            mail.subject shouldBe "Sign-ins to Acme are limited"
            listOf(mail.text, mail.html).forEach {
                it shouldContain "At 2026-12-24 10:00 UTC, a limit on sign-ins to Acme ran out."
                it shouldContain "For now, checking passwords and codes is limited for new devices."
                it shouldContain "12 sign-in attempts failed, and they named 3 accounts"
            }
        }

        test("a missing variable names itself and shows no values") {
            val failure =
                shouldThrow<IllegalStateException> {
                    templates.render(MailTemplate.INVITATION, mapOf("tenant" to "secret-tenant"))
                }

            failure.message shouldContain "link"
            failure.message shouldNotContain "secret-tenant"
        }
    })
