package idp.audience.login.web

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.time.Duration
import java.time.Instant

private val NOW = Instant.parse("2027-01-15T10:00:00Z")
private val MONTH = Duration.ofDays(30)

private fun PasskeyOffer.value() = cookie.substringBefore(';').substringAfter('=')

class PasskeyOfferCookieTest :
    FunSpec({
        test("the cookie stays on this host, away from scripts and other sites, for as long as browsers allow") {
            val attributes = PasskeyOfferCookie.next(null, NOW).cookie.split("; ")

            attributes.first() shouldStartWith "__Host-"
            attributes.first() shouldBe "${PasskeyOfferCookie.NAME}=1.${NOW.epochSecond}"
            attributes.drop(1).shouldContainExactlyInAnyOrder("Path=/", "Secure", "HttpOnly", "SameSite=Strict", "Max-Age=34560000")
        }

        test("a browser is offered a passkey twice, 30 days apart, and never again") {
            val first = PasskeyOfferCookie.next(null, NOW)
            first.due shouldBe true

            val early = PasskeyOfferCookie.next(first.value(), NOW + MONTH - Duration.ofSeconds(1))
            early.due shouldBe false
            early.value() shouldBe first.value()

            val second = PasskeyOfferCookie.next(early.value(), NOW + MONTH)
            second.due shouldBe true

            val later = PasskeyOfferCookie.next(second.value(), NOW + Duration.ofDays(3650))
            later.due shouldBe false
            later.value() shouldBe second.value()
        }

        test("a value we never issued counts as no offer") {
            listOf("", "1", "0.1800000000", "3.1800000000", "1.", "1.-5", "1.99999999999", "a.b", "1.1800000000; Path=/").forEach {
                val offer = PasskeyOfferCookie.next(it, NOW)
                offer.due shouldBe true
                offer.value() shouldBe "1.${NOW.epochSecond}"
            }
        }
    })
