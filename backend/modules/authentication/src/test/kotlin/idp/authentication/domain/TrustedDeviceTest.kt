package idp.authentication.domain

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

private val MOMENT: Instant = Instant.parse("2026-12-01T09:00:00Z")
private const val TOKENS = 100

class TrustedDeviceTest :
    FunSpec({
        context("a device token") {
            test("holds 256 random bits in base64url without padding") {
                val tokens = (1..TOKENS).map { DeviceToken.generate(SecureRandom()).value }

                tokens.toSet() shouldHaveSize TOKENS
                tokens.forEach { Base64.getUrlDecoder().decode(it).size shouldBe 32 }
                tokens.forEach { it shouldNotContain "=" }
            }

            test("is stored as its SHA-256") {
                val token = DeviceToken.generate(SecureRandom())

                token.hash().toList() shouldBe MessageDigest.getInstance("SHA-256").digest(token.value.toByteArray()).toList()
            }

            test("never prints its value") {
                val token = DeviceToken.generate(SecureRandom())

                "$token" shouldNotContain token.value
                "${DeviceTrust(token, DeviceGrant.NEW, 0)}" shouldNotContain token.value
            }
        }

        context("a trusted device") {
            test("lives 90 days from its first login, and not a moment longer") {
                val device = TrustedDevice.trust(ByteArray(32), UUID.randomUUID(), MOMENT)

                device.createdAt shouldBe MOMENT
                device.lastLoginAt shouldBe MOMENT
                device.expiresAt shouldBe MOMENT.plus(Duration.ofDays(90))
                device.isLive(MOMENT.plus(Duration.ofDays(90)).minusNanos(1)) shouldBe true
                device.isLive(MOMENT.plus(Duration.ofDays(90))) shouldBe false
            }

            test("a renewal moves its expiry 90 days past the login and keeps when it was first trusted") {
                val device = TrustedDevice.trust(ByteArray(32), UUID.randomUUID(), MOMENT)
                val later = MOMENT.plus(Duration.ofDays(45))

                device.renew(later)

                device.createdAt shouldBe MOMENT
                device.lastLoginAt shouldBe later
                device.expiresAt shouldBe later.plus(Duration.ofDays(90))
            }

            test("prints neither its token hash nor more than its id, user and expiry") {
                val device = TrustedDevice.trust(ByteArray(32) { 7 }, UUID.randomUUID(), MOMENT)

                "$device" shouldBe "TrustedDevice(${device.id}, user=${device.userId}, expiresAt=${device.expiresAt})"
            }
        }
    })
