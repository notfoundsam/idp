package idp.identity.domain

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class UsernameTest :
    FunSpec({
        test("keeps the spelling and the leading zeros") {
            Username.of(" 00123 ").value shouldBe "00123"
            Username.of("Ada.Lovelace_1-b").value shouldBe "Ada.Lovelace_1-b"
        }

        test("takes the full-width digits of a Japanese keyboard") {
            Username.of("\uFF11\uFF10\uFF12").value shouldBe "102"
        }

        test("refuses an address, look-alike letters, blanks and a bad length") {
            listOf("", " ", "ada@acme.test", "a b", "\u0430da", ".ada", "-1", "ada/1", "a\u0000", "a".repeat(65)).forEach {
                shouldThrow<InvalidUsername> { Username.of(it) }
            }
            Username.of("a".repeat(64)).value.length shouldBe 64
        }

        test("neither toString nor the refusal tells it") {
            Username.of("lovelace").toString() shouldBe "l***"
            shouldThrow<InvalidUsername> { Username.of("love lace") }.message shouldNotContain "lace"
        }

        test("a new user needs an email or a username") {
            shouldThrow<LoginRequired> { Logins(null, null) }
        }
    })
