package idp.sharedkernel.crypto.adapter

import idp.sharedkernel.crypto.KeyManagementException
import idp.sharedkernel.crypto.KeyManagementUnavailableException
import idp.sharedkernel.crypto.KeyNotFoundException
import idp.sharedkernel.crypto.WrongKeyException
import idp.sharedkernel.crypto.requireKeyAlias
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

internal const val TRANSIT_PREFIX = "hcvault://transit/"
private const val TOKEN_HEADER = "X-Vault-Token"
private const val BAD_REQUEST = 400
private const val NOT_FOUND = 404
private val TIMEOUT: Duration = Duration.ofSeconds(5)
private val MISSING_KEY = Regex("not found|no existing key")

internal fun transitName(keyUri: String): String {
    require(keyUri.startsWith(TRANSIT_PREFIX)) { "Not an OpenBao transit key: $keyUri" }
    return requireKeyAlias(keyUri.removePrefix(TRANSIT_PREFIX))
}

/** The engine of OpenBao that keeps the keys. Not a data class: `toString` must not print the token. */
internal class OpenBaoTransit(
    private val address: URI,
    private val token: String,
) {
    private val client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
    private val json = JsonMapper.builder().build()

    fun call(
        method: String,
        path: String,
        keyUri: String,
        body: Map<String, Any>? = null,
    ): JsonNode {
        val response = send(method, path, body)
        val reply =
            try {
                json.readTree(response.body().ifEmpty { "{}" })
            } catch (e: JacksonException) {
                throw KeyManagementUnavailableException("OpenBao answered ${response.statusCode()} with an unreadable body", e)
            }
        if (response.statusCode() in 200..299) return reply
        throw failure(response.statusCode(), path, keyUri, reply)
    }

    private fun send(
        method: String,
        path: String,
        body: Map<String, Any>?,
    ): HttpResponse<String> {
        val publisher = body?.let { BodyPublishers.ofString(json.writeValueAsString(it)) } ?: BodyPublishers.noBody()
        val request =
            HttpRequest
                .newBuilder(address.resolve("/v1/transit/$path"))
                .timeout(TIMEOUT)
                .header(TOKEN_HEADER, token)
                .method(method, publisher)
                .build()
        return try {
            client.send(request, BodyHandlers.ofString())
        } catch (e: IOException) {
            throw KeyManagementUnavailableException("OpenBao is unreachable", e)
        }
    }

    private fun failure(
        status: Int,
        path: String,
        keyUri: String,
        reply: JsonNode,
    ): KeyManagementException {
        val errors = reply.path("errors").joinToString { it.asString() }
        return when {
            status == NOT_FOUND || (status == BAD_REQUEST && MISSING_KEY.containsMatchIn(errors)) -> KeyNotFoundException(keyUri)
            status == BAD_REQUEST && path.startsWith("decrypt/") -> WrongKeyException(keyUri)
            else -> KeyManagementUnavailableException("OpenBao answered $status: $errors")
        }
    }
}
