package idp.app.scim

import idp.app.login.Browser
import idp.app.login.Reply
import idp.app.login.TestTenant
import idp.app.login.text
import idp.identity.application.DirectoryTokenService
import idp.sharedkernel.audit.Actor
import org.springframework.context.ConfigurableApplicationContext
import java.net.http.HttpRequest
import java.util.UUID

const val SCIM_USERS = "/api/scim/v2/Users"
const val SCIM_GROUPS = "/api/scim/v2/Groups"

fun ConfigurableApplicationContext.directoryToken(
    tenant: TestTenant,
    name: String = "Entra ID",
) = tenant.acting { getBean(DirectoryTokenService::class.java).create(name, 30, Actor.System) }

/** The directory of a customer, which keeps no cookie. */
class DirectoryClient(
    private val application: ConfigurableApplicationContext,
    private val tenant: TestTenant,
    private val token: String,
) {
    fun get(path: String) = call("GET", path)

    fun post(
        path: String,
        body: String,
    ) = call("POST", path, body)

    fun put(
        path: String,
        body: String,
    ) = call("PUT", path, body)

    fun patch(
        path: String,
        vararg operations: String,
    ) = call("PATCH", path, """{"Operations":[${operations.joinToString(",")}]}""")

    fun delete(path: String) = call("DELETE", path)

    fun call(
        method: String,
        path: String,
        body: String? = null,
        publisher: HttpRequest.BodyPublisher = body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody(),
    ): Reply = Browser(application, tenant.host).send(method, path, publisher, "Authorization", "Bearer $token")

    fun created(
        email: String,
        externalId: String? = null,
    ): UUID {
        val external = externalId?.let { ""","externalId":"$it"""" }.orEmpty()
        val reply = post(SCIM_USERS, """{"userName":"$email","displayName":"Somebody"$external}""")
        check(reply.status == 201) { "Creating answered ${reply.status} ${reply.body}" }
        return UUID.fromString(reply.json().text("id"))
    }
}
