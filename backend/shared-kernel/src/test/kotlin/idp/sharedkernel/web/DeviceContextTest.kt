package idp.sharedkernel.web

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.util.UUID

private const val TOKEN = "a-device-token"

class DeviceContextTest :
    FunSpec({
        val hash = ByteArray(32) { it.toByte() }

        test("nothing is read until the first question, and the answer is kept for the request") {
            val user = UUID.randomUUID()
            var lookups = 0
            val device =
                DeviceContext(TOKEN, hash) {
                    lookups++
                    setOf(user)
                }

            lookups shouldBe 0
            device.knownToTenant shouldBe true
            device.trustedFor(user) shouldBe true
            device.trustedUserIds shouldBe setOf(user)

            lookups shouldBe 1
        }

        test("the lookup gets the hash of the token") {
            var asked: ByteArray? = null
            val device =
                DeviceContext(TOKEN, hash) {
                    asked = it
                    emptySet()
                }

            device.knownToTenant shouldBe false

            asked shouldBe hash
        }

        test("a token with no live row is unknown and trusted for nobody") {
            val device = DeviceContext(TOKEN, hash) { emptySet() }

            device.knownToTenant shouldBe false
            device.trustedFor(UUID.randomUUID()) shouldBe false
            device.trustedUserIds.shouldBeEmpty()
        }

        test("a device trusted by several users of one browser is trusted for each, and for no one else") {
            val (first, second) = UUID.randomUUID() to UUID.randomUUID()
            val device = DeviceContext(TOKEN, hash) { setOf(first, second) }

            device.trustedUserIds shouldContainExactlyInAnyOrder listOf(first, second)
            device.trustedFor(UUID.randomUUID()) shouldBe false
        }

        test("the unknown device has no token and reads nothing") {
            DeviceContext.UNKNOWN.token.shouldBeNull()
            DeviceContext.UNKNOWN.tokenHash.shouldBeNull()
            DeviceContext.UNKNOWN.knownToTenant shouldBe false
        }

        test("the text of the context never shows the token") {
            DeviceContext(TOKEN, hash) { emptySet() }.toString() shouldNotContain TOKEN
            DeviceContext.UNKNOWN.toString() shouldBe "DeviceContext(unknown)"
        }

        test("the context holds only inside its scope, and outside it every device is unknown") {
            val device = DeviceContext(TOKEN, hash) { emptySet() }
            DeviceContext.currentOrNull().shouldBeNull()

            DeviceContext.with(device) { DeviceContext.current() } shouldBe device

            DeviceContext.currentOrNull().shouldBeNull()
            DeviceContext.current() shouldBe DeviceContext.UNKNOWN
        }
    })
