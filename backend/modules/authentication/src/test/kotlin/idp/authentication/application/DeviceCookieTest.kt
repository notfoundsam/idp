package idp.authentication.application

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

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
    })
