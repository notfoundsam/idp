package idp.authentication.application

import idp.authentication.domain.DeviceToken
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.security.SecureRandom

class DeviceCookieTest :
    FunSpec({
        test("the name carries the __Host- prefix") {
            DeviceCookie.NAME shouldStartWith "__Host-"
        }

        test("the cookie stays on this host, away from scripts and other sites, for the 90 days of the trust") {
            val attributes = DeviceCookie.issue("token").split("; ")

            attributes.first() shouldBe "${DeviceCookie.NAME}=token"
            attributes.drop(1).shouldContainExactlyInAnyOrder("Path=/", "Secure", "HttpOnly", "SameSite=Strict", "Max-Age=7776000")
        }

        test("an issued token hashes as the table stores it") {
            val token = DeviceToken.generate(SecureRandom())

            DeviceCookie.hash(token.value) shouldBe token.hash()
        }

        test("a value we never issued marks no device") {
            listOf(
                "",
                "made-up",
                "A".repeat(42),
                "A".repeat(44),
                "A".repeat(42) + "=",
                "A".repeat(42) + "+",
                "A".repeat(42) + "/",
                "A".repeat(42) + ".",
            ).forEach { DeviceCookie.hash(it).shouldBeNull() }
        }
    })
