package idp.worker.mail

import org.springframework.core.io.ClassPathResource
import org.springframework.web.util.HtmlUtils

private val PLACEHOLDER = Regex("""\{\{(\w+)}}""")
private val CONTROL_CHARACTERS = Regex("""\p{Cntrl}+""")

enum class MailTemplate(
    val file: String,
    val subject: String,
) {
    INVITATION("invitation", "You are invited to {{tenant}}"),
    PASSWORD_RESET("password-reset", "Reset your {{tenant}} password"),
    EMAIL_CHANGE_CONFIRMATION("email-change-confirmation", "Confirm your new {{tenant}} email"),
    EMAIL_CHANGED("email-changed", "Your {{tenant}} email was changed"),
    EMAIL_REMOVED("email-removed", "Your email was removed from your {{tenant}} account"),
    PASSWORD_CHANGED("password-changed", "Your {{tenant}} password was changed"),
    MFA_RESET("mfa-reset", "The second factors of your {{tenant}} account were reset"),
    FACTOR_ADDED("factor-added", "{{factor}} was added to your {{tenant}} account"),
    OPERATOR_ENROLMENT("operator-enrolment", "Enrol your passkey for {{host}}"),
    OPERATOR_ALERT("operator-alert", "{{headline}} on {{host}}"),
    DIRECTORY_TOKEN_EXPIRING("directory-token-expiring", "The directory token of {{tenant}} ends on {{day}}"),
    PROVISIONING_BROKEN("provisioning-broken", "{{service}} no longer hears from {{tenant}}"),
    PRODUCT_OUTAGE("product-outage", "{{product}} takes no accounts from {{host}}"),
    LOGIN_PRESSURE("login-pressure", "Sign-ins to {{tenant}} are limited"),
}

class RenderedMail(
    val subject: String,
    val text: String,
    val html: String,
)

/** Substitution only: a template engine would bring an expression language to a place that handles tenant-controlled text. */
class MailTemplates {
    private val texts = MailTemplate.entries.associateWith { source("${it.file}.txt") }
    private val htmls = MailTemplate.entries.associateWith { source("${it.file}.html") }

    fun render(
        template: MailTemplate,
        variables: Map<String, String>,
    ): RenderedMail {
        // Keeps tenant-controlled text on its line, without relying on the mail library to fold headers safely.
        val values = variables.mapValues { CONTROL_CHARACTERS.replace(it.value, " ") }
        return RenderedMail(
            subject = fill(template, template.subject, values),
            text = fill(template, texts.getValue(template), values),
            html = fill(template, htmls.getValue(template), values.mapValues { HtmlUtils.htmlEscape(it.value) }),
        )
    }

    private fun source(file: String): String = ClassPathResource("mail/$file").getContentAsString(Charsets.UTF_8)

    private fun fill(
        template: MailTemplate,
        source: String,
        values: Map<String, String>,
    ): String =
        PLACEHOLDER.replace(source) { match ->
            val name = match.groupValues[1]
            checkNotNull(values[name]) { "Mail template $template needs the variable $name" }
        }
}
