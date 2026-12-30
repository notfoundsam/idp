package idp.identity.domain.credential

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import java.security.SecureRandom

private const val CODES = 200
private const val CODE = "ABCDE-FGHIJ"

class DeviceCodeTest :
    FunSpec({
        test("a code has ten characters of Base32 from the given CSPRNG, 50 bits, in two groups") {
            val bounds = mutableListOf<Int>()
            val random =
                object : SecureRandom() {
                    override fun nextInt(bound: Int): Int = super.nextInt(bound).also { bounds += bound }
                }

            DeviceCode.generate(random).value shouldMatch Regex("[A-Z2-7]{5}-[A-Z2-7]{5}")

            bounds shouldBe List(10) { 32 }
        }

        test("codes differ") {
            List(CODES) { DeviceCode.generate(SecureRandom()).value }.toSet() shouldHaveSize CODES
        }

        test("the hash does not depend on case, spaces or dashes, and differs for another code") {
            listOf("abcde-fghij", "ABCDEFGHIJ", " ABCDE FGHIJ ").forEach { DeviceCode(it).hash() shouldBe DeviceCode(CODE).hash() }
            DeviceCode(CODE).hash().contentEquals(DeviceCode("ABCDE-FGHI2").hash()) shouldBe false
        }

        test("the code stays out of toString") {
            DeviceCode(CODE).toString() shouldNotContain "ABCDE"
        }
    })
