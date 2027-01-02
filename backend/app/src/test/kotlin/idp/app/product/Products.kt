package idp.app.product

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.TestTenant
import idp.catalog.TestProduct
import idp.federation.application.FederationService
import idp.federation.application.ProductSp
import idp.federation.application.SpSettings
import org.springframework.context.ConfigurableApplicationContext
import java.net.http.HttpRequest

const val PRODUCT_USERS = "/api/product/users"
const val PRODUCT_KEYS = "/api/product/keys"

fun userBody(
    email: String,
    name: String? = null,
) = if (name == null) """{"email":"$email"}""" else """{"email":"$email","name":"$name"}"""

fun TestTenant.origin() = "https://$host"

/** What operators and `worker` do to the catalog and the tenants, without either: the rows and the Service Providers. */
class Products(
    private val environment: LoginEnvironment,
    private val application: ConfigurableApplicationContext,
) {
    private val sql = environment.sql
    private val held = mutableMapOf<TestTenant, List<ProductSp>>()

    fun register(name: String): TestProduct {
        val product = TestProduct()
        sql.update(
            """
            INSERT INTO platform.catalog_products (id, name, entity_id, acs_url, signing_certificates, authn_requests_signed,
                released_attributes, signed_part, signature_algorithm, created_at)
            VALUES (?, ?, ?, ?, '{}', false, '{}', 'ASSERTION', 'RSA_PSS_SHA256', now())
            """,
            product.id,
            name,
            "https://${product.id}.test/saml",
            "https://${product.id}.test/acs",
        )
        sql.update(
            "INSERT INTO platform.catalog_product_keys (kid, product_id, public_key, added_at) VALUES (?, ?, ?, now())",
            product.kid,
            product.id,
            product.keys.public.encoded,
        )
        return product
    }

    fun takesAccounts(
        product: TestProduct,
        url: String?,
    ) = sql.update("UPDATE platform.catalog_products SET scim_url = ? WHERE id = ?", url, product.id)

    /** The tenant holds the product, and `worker` has not been there yet. */
    fun give(
        product: TestProduct,
        tenant: TestTenant = environment.acme,
    ) {
        sql.update("INSERT INTO platform.tenant_products (tenant_id, product_id) VALUES (?, ?)", tenant.context.tenantId, product.id)
    }

    /** `worker` has been there. */
    fun bring(
        product: TestProduct,
        name: String,
        tenant: TestTenant = environment.acme,
        running: Boolean = true,
    ) {
        val entityId = "https://${product.id}.test/saml"
        val acs = "https://${product.id}.test/acs"
        val sp = ProductSp(product.id, entityId, name, acs, emptyList(), authnRequestsSigned = false, SpSettings(), running)
        val all = held[tenant].orEmpty().filterNot { it.productId == product.id } + sp
        held[tenant] = all
        tenant.acting { application.getBean(FederationService::class.java).syncProducts({ all }) { _, _ -> } }
    }

    fun ready(
        name: String,
        tenant: TestTenant = environment.acme,
    ): TestProduct =
        register(name).also {
            give(it, tenant)
            bring(it, name, tenant)
        }
}

/** The backend of a product, which keeps no cookie. */
class ProductBackend(
    private val application: ConfigurableApplicationContext,
    private val product: TestProduct,
    private val tenant: TestTenant,
) {
    fun ensure(
        email: String,
        name: String? = null,
    ): Reply = call("PUT", PRODUCT_USERS, userBody(email, name))

    fun ensureByUsername(username: String): Reply = call("PUT", PRODUCT_USERS, """{"username":"$username"}""")

    fun remove(subject: String): Reply = call("DELETE", "$PRODUCT_USERS/$subject")

    fun call(
        method: String,
        path: String,
        body: String? = null,
        token: String = product.token(tenant.origin()),
    ): Reply {
        val publisher = body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody()
        return Browser(application, tenant.host).send(method, path, publisher, "Authorization", "Bearer $token")
    }
}
