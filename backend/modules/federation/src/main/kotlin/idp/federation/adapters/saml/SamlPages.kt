package idp.federation.adapters.saml

import java.net.URI
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val NONCE_BYTES = 16

const val LOGIN_FAILED_PAGE = "/login/failed"
const val NO_ACCESS_PAGE = "/login/no-access"

/** [csp] replaces the closed default policy, which a page without it keeps. A page with a [location] sends the browser on there. */
internal class SamlPage(
    val status: Int,
    val html: String,
    val csp: String? = null,
    val location: String? = null,
)

internal object SamlPages {
    private val random = SecureRandom()

    /** The login app says it in the language of the user. The address holds nothing of the request and not which check failed. */
    fun failed(reference: String): SamlPage = leadingTo("$LOGIN_FAILED_PAGE?reference=$reference")

    /**
     * Only after a login, so an anonymous visitor never learns who may reach which SP. The address names the SP by its ID alone, and the
     * page asks the API for its name with the session, so nobody can put words of their own on it.
     */
    fun denied(
        spId: UUID,
        reference: String,
        at: Instant,
        needsEmail: Boolean = false,
    ): SamlPage {
        val reason = if (needsEmail) "&reason=email" else ""
        return leadingTo("$NO_ACCESS_PAGE?application=$spId&reference=$reference&at=${at.epochSecond}$reason")
    }

    private fun leadingTo(location: String) = SamlPage(303, "", location = location)

    /**
     * A navigation the page starts itself counts as same-site, unlike the redirect of a cross-site POST, so the `SameSite` cookies of
     * this host come along. A meta refresh needs no script, and the closed policy allows it. The link is for a browser without scripts,
     * which may not follow a refresh either, and would otherwise flash up at every login.
     */
    fun bounce(path: String): SamlPage {
        val target = escape(path)
        return SamlPage(
            200,
            page(
                "Signing in",
                """<noscript><p><a href="$target">Continue</a></p></noscript>""",
                """<meta http-equiv="refresh" content="0;url=$target">""",
            ),
        )
    }

    /** The policy lets the form go to this ACS only. A browser without scripts shows the button. */
    fun post(
        acsUrl: String,
        samlResponse: String,
        relayState: String?,
    ): SamlPage {
        val nonce = Base64.getEncoder().encodeToString(ByteArray(NONCE_BYTES).also(random::nextBytes))
        val relay = relayState?.let { """<input type="hidden" name="RelayState" value="${escape(it)}">""" }.orEmpty()
        val body =
            """
            <form method="post" action="${escape(acsUrl)}">
            <input type="hidden" name="SAMLResponse" value="${escape(samlResponse)}">
            $relay
            <noscript><button type="submit">Continue</button></noscript>
            </form>
            <script nonce="$nonce">document.forms[0].submit()</script>
            """.trimIndent()
        val csp = "default-src 'none'; script-src 'nonce-$nonce'; form-action ${source(acsUrl)}; base-uri 'none'; frame-ancestors 'none'"
        return SamlPage(200, page("Signing in", body), csp)
    }

    /** CSP matches the path of a source and ignores its query. `;` and `,` would end the source, so they stay encoded. */
    private fun source(url: String): String {
        val uri = URI(url)
        val port = if (uri.port == -1) "" else ":${uri.port}"
        val path =
            uri.rawPath
                .orEmpty()
                .replace(";", "%3B")
                .replace(",", "%2C")
                .ifEmpty { "/" }
        return "${uri.scheme}://${uri.host}$port$path"
    }

    private fun page(
        title: String,
        body: String,
        head: String = "",
    ) = """
        <!doctype html>
        <html lang="en"><head><meta charset="utf-8"><title>$title</title>$head</head>
        <body>$body</body></html>
        """.trimIndent()

    private fun escape(value: String): String =
        buildString {
            value.forEach { char ->
                when (char) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(char)
                }
            }
        }
}
