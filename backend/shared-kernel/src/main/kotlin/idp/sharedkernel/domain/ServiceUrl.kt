package idp.sharedkernel.domain

import java.net.URI
import java.net.URISyntaxException

private const val MAX_LENGTH = 2048
private const val HTTPS_PORT = 443

/** The last label of a public name starts with a letter, and that of `127.1`, `2130706433` or `0x7f.1` does not. */
private val HOST = Regex("""([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]([a-z0-9-]*[a-z0-9])?""", RegexOption.IGNORE_CASE)

/** Where a service takes SCIM calls, without a slash at the end. An admin gives it for a service of theirs, an operator for a product. */
@JvmInline
value class ServiceUrl private constructor(
    val value: String,
) {
    val host: String get() = URI(value).host

    companion object {
        /** Null for anything but `https` to a public-looking name on port 443. [local] also takes the plain names of a local network. */
        fun parse(
            raw: String,
            local: Boolean = false,
        ): ServiceUrl? {
            val uri =
                try {
                    URI(raw.trim())
                } catch (_: URISyntaxException) {
                    return null
                }
            val scheme = uri.scheme?.lowercase()
            val allowed =
                raw.length <= MAX_LENGTH &&
                    !uri.host.isNullOrEmpty() &&
                    uri.rawUserInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    uri.normalize() == uri &&
                    if (local) {
                        scheme == "http" || scheme == "https"
                    } else {
                        scheme == "https" && uri.port in setOf(-1, HTTPS_PORT) && HOST.matches(uri.host)
                    }
            return if (allowed) ServiceUrl(uri.toString().trimEnd('/')) else null
        }
    }
}
