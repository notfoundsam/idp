package idp.app.product

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.text
import idp.app.scim.DirectoryClient
import idp.app.scim.SCIM_USERS
import idp.app.scim.directoryToken
import idp.sharedkernel.testing.TestValkey
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

private const val REFUSED_A_MINUTE = 30
private const val CALLS_A_MINUTE = 600
private const val CALLERS = 8

/** A tenant and products of its own, since the pooled tenants of every clone share their ids and so their buckets. */
class ProductLimitsTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application =
            environment.start(
                "--VALKEY_URL=${TestValkey.shared.url}",
                "--THROTTLE_IP_HMAC_KEY=${UUID.randomUUID()}",
                "--idp.throttle.valkey.timeout=5s",
                "--idp.throttle.valkey.connect-timeout=10s",
                "--idp.tenants.cache-ttl=0s",
                "--idp.products.cache-ttl=0s",
                throttled = true,
            )
        val tenant = environment.ownTenant("limited.idp.test")
        val products = Products(environment, application)

        afterSpec { application.close() }

        test("refused tokens of one address are limited, and a product behind it is not") {
            val product = products.ready("Behind", tenant)
            val stranger = Browser(application, tenant.host)
            repeat(REFUSED_A_MINUTE) { stranger.send("PUT", PRODUCT_USERS).status shouldBe 401 }

            stranger.send("PUT", PRODUCT_USERS).run {
                status shouldBe 429
                header("Retry-After").shouldNotBeNull()
            }
            ProductBackend(application, product, tenant).ensure("ada@${tenant.host}").status shouldBe 201
        }

        test("refused tokens of a directory have a bucket of their own, and one with a token goes on") {
            val directory = DirectoryClient(application, tenant, application.directoryToken(tenant).value)
            val stranger = DirectoryClient(application, tenant, "guess")
            repeat(REFUSED_A_MINUTE) { stranger.get(SCIM_USERS).status shouldBe 401 }

            stranger.get(SCIM_USERS).run {
                status shouldBe 429
                header("Retry-After").shouldNotBeNull()
                json().text("status") shouldBe "429"
            }
            directory.get(SCIM_USERS).status shouldBe 200
        }

        test("a product is limited in one tenant and call, and another product is not") {
            val busy = ProductBackend(application, products.ready("Busy", tenant), tenant)
            val calm = ProductBackend(application, products.ready("Calm", tenant), tenant)
            val replies = mutableListOf<Reply>()
            val callers = Executors.newFixedThreadPool(CALLERS)

            // The bucket fills up again meanwhile, and on a busy machine one caller alone is too slow to empty it.
            try {
                while (replies.none { it.status == 429 } && replies.size < 5 * CALLS_A_MINUTE) {
                    replies += callers.invokeAll(List(10 * CALLERS) { Callable { busy.remove("nobody") } }).map { it.get() }
                }
            } finally {
                callers.shutdownNow()
            }

            val (refused, allowed) = replies.partition { it.status == 429 }
            allowed.size shouldBeGreaterThanOrEqual CALLS_A_MINUTE
            refused.first().header("Retry-After").shouldNotBeNull()
            calm.remove("nobody").status shouldBe 404
            busy.ensure("busy@${tenant.host}").status shouldBe 201
        }
    })
