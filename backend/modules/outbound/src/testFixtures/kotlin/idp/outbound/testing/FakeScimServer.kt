package idp.outbound.testing

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

private val json = JsonMapper.builder().build()
private val FILTER = Regex("""(userName|externalId) eq "((?:[^"\\]|\\.)*)"""")

/** [path] as it came, still encoded. */
class ScimCall(
    val method: String,
    val path: String,
    val token: String?,
    val body: JsonNode?,
)

/** What [FakeScimServer.answer] makes a call get instead of its answer. */
class ScimAnswer(
    val status: Int,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
    val delayMillis: Long = 0,
)

/** The user endpoints of a SCIM service on the host, which keeps its accounts in memory and every call it got. */
class FakeScimServer(
    private val token: String = "service-token",
    private val patches: Boolean = true,
) : AutoCloseable {
    val calls = CopyOnWriteArrayList<ScimCall>()
    private val accounts = ConcurrentHashMap<String, ObjectNode>()

    /** Asked before each call. Null leaves the call to the server. */
    @Volatile
    var answer: (ScimCall) -> ScimAnswer? = { null }

    /** Asked for the token of each call. */
    @Volatile
    var accepts: (String?) -> Boolean = { it == token }

    private val threads = Executors.newCachedThreadPool()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = threads
            createContext("/scim/v2") { exchange -> exchange.use { handle(it) } }
            start()
        }

    val url = "http://127.0.0.1:${server.address.port}/scim/v2"

    /** The accounts by `userName`. */
    fun accounts(): Map<String, JsonNode> = accounts.values.associateBy { it.path("userName").asString() }

    /** Puts an account in as its admin would, and answers its ID. */
    fun add(
        userName: String,
        id: String = UUID.randomUUID().toString(),
        attributes: Map<String, String> = emptyMap(),
    ): String {
        val account =
            json
                .createObjectNode()
                .put("id", id)
                .put("userName", userName)
                .put("active", true)
        attributes.forEach { (name, value) -> account.put(name, value) }
        accounts[id] = account
        return id
    }

    fun remove(id: String) {
        accounts.remove(id)
    }

    fun count(method: String): Int = calls.count { it.method == method }

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        val content = exchange.requestBody.readAllBytes()
        val call =
            ScimCall(
                exchange.requestMethod,
                exchange.requestURI.rawPath.removePrefix("/scim/v2") +
                    exchange.requestURI.rawQuery
                        ?.let { "?$it" }
                        .orEmpty(),
                exchange.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer "),
                content.takeIf { it.isNotEmpty() }?.let(json::readTree),
            )
        calls += call
        val answer = answer(call) ?: serve(call)
        Thread.sleep(answer.delayMillis)
        answer.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        exchange.responseHeaders.add("Content-Type", "application/scim+json")
        val body = answer.body.toByteArray()
        exchange.sendResponseHeaders(answer.status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) exchange.responseBody.write(body)
    }

    private fun serve(call: ScimCall): ScimAnswer {
        if (!accepts(call.token)) return error(401)
        val path = call.path.substringBefore('?')
        if (path == "/ServiceProviderConfig") return ScimAnswer(200, """{"patch":{"supported":$patches}}""")
        if (path == "/Users") return if (call.method == "POST") create(call) else list(call)
        val id = URLDecoder.decode(path.removePrefix("/Users/"), Charsets.UTF_8)
        val account = accounts[id] ?: return error(404)
        return when (call.method) {
            "GET" -> ScimAnswer(200, account.toString())
            "PUT" -> put(id, call)
            "PATCH" -> if (patches) patch(account, call) else error(501)
            "DELETE" -> ScimAnswer(204).also { accounts.remove(id) }
            else -> error(405)
        }
    }

    private fun list(call: ScimCall): ScimAnswer {
        val query = URLDecoder.decode(call.path.substringAfter('?', ""), Charsets.UTF_8)
        val (attribute, value) = FILTER.find(query)?.destructured ?: return listed(accounts.values)
        val wanted = value.replace(Regex("""\\(.)"""), "$1")
        return listed(accounts.values.filter { it.path(attribute).asString("").equals(wanted, ignoreCase = attribute == "userName") })
    }

    private fun listed(found: Collection<ObjectNode>): ScimAnswer {
        val body = json.createObjectNode().put("totalResults", found.size)
        body.putArray("Resources").addAll(found)
        return ScimAnswer(200, body.toString())
    }

    @Synchronized
    private fun create(call: ScimCall): ScimAnswer {
        val account = checkNotNull(call.body) as ObjectNode
        if (accounts().keys.any { it.equals(account.path("userName").asString(), ignoreCase = true) }) return error(409)
        if (accounts.values.any { it.has("externalId") && it.path("externalId") == account.path("externalId") }) return error(409)
        val id = UUID.randomUUID().toString()
        accounts[id] = account.put("id", id)
        return ScimAnswer(201, account.toString())
    }

    private fun put(
        id: String,
        call: ScimCall,
    ): ScimAnswer {
        accounts[id] = (checkNotNull(call.body) as ObjectNode).put("id", id)
        return ScimAnswer(200, accounts[id].toString())
    }

    private fun patch(
        account: ObjectNode,
        call: ScimCall,
    ): ScimAnswer {
        checkNotNull(call.body).path("Operations").forEach {
            val path = it.path("path").asString()
            if (it.path("op").asString() == "remove") account.remove(path) else account.set(path, it.path("value"))
        }
        return ScimAnswer(200, account.toString())
    }

    private fun error(status: Int) =
        ScimAnswer(status, """{"schemas":["urn:ietf:params:scim:api:messages:2.0:Error"],"status":"$status","detail":"remote-detail"}""")

    private fun HttpExchange.use(block: (HttpExchange) -> Unit) =
        try {
            block(this)
        } finally {
            close()
        }
}
