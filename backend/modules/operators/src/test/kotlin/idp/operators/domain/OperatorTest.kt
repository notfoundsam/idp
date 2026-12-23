package idp.operators.domain

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val NOW: Instant = Instant.parse("2026-12-22T10:00:00Z")
private val INVITATION: Duration = Duration.ofHours(72)

private fun invited(
    displayName: String = "Ada Lovelace",
    email: String = "ada@ops.test",
) = Operator.invited(displayName, email, "arn:aws:iam::123456789012:user/ada", AddedVia.BREAK_GLASS, NOW, NOW.plus(INVITATION))

private fun Operator.with(
    status: OperatorStatus,
    sessionsValidAfter: Instant = this.sessionsValidAfter,
    approverSince: Instant? = NOW,
) = Operator(id, displayName, email, status, invitedUntil, sessionsValidAfter, addedBy, addedVia, createdAt, version, approverSince)

class OperatorTest :
    FunSpec({
        context("an invited operator") {
            test("starts invited until the end of the invitation, with sessions counted from now") {
                val operator = invited()

                operator.status shouldBe OperatorStatus.INVITED
                operator.invitedUntil shouldBe NOW.plus(INVITATION)
                operator.sessionsValidAfter shouldBe NOW
                operator.createdAt shouldBe NOW
                operator.version shouldBe 0L
                operator.addedVia shouldBe AddedVia.BREAK_GLASS
            }

            test("has a live invitation until it ends") {
                val operator = invited()

                operator.hasLiveInvitation(NOW.plus(INVITATION).minusSeconds(1)) shouldBe true
                operator.hasLiveInvitation(NOW.plus(INVITATION)) shouldBe false
            }

            test("that is active or removed has no invitation") {
                invited().with(OperatorStatus.ACTIVE).hasLiveInvitation(NOW) shouldBe false
                invited().with(OperatorStatus.REMOVED).hasLiveInvitation(NOW) shouldBe false
            }

            test("does not print its address") {
                invited().toString().contains("ada@") shouldBe false
            }
        }

        context("a session") {
            test("is accepted from an active operator once it started after the last invalidation") {
                val operator = invited().with(OperatorStatus.ACTIVE)

                operator.acceptsSessionFrom(NOW.plusMillis(1)) shouldBe true
                operator.acceptsSessionFrom(NOW) shouldBe false
                operator.acceptsSessionFrom(NOW.minusSeconds(1)) shouldBe false
            }

            test("is refused from an invited or removed operator") {
                invited().acceptsSessionFrom(NOW.plusSeconds(1)) shouldBe false
                invited().with(OperatorStatus.REMOVED).acceptsSessionFrom(NOW.plusSeconds(1)) shouldBe false
            }
        }

        context("an approval") {
            test("counts while its operator is active and made it after its sessions last ended") {
                val operator = invited().with(OperatorStatus.ACTIVE)

                operator.countsApprovalAt(NOW.plusMillis(1)) shouldBe true
                operator.countsApprovalAt(NOW) shouldBe false
                invited().countsApprovalAt(NOW.plusSeconds(1)) shouldBe false
                invited().with(OperatorStatus.REMOVED).countsApprovalAt(NOW.plusSeconds(1)) shouldBe false
            }

            test("counts only while its operator is an approver who became one before it") {
                val later = NOW.plusSeconds(60)
                val operator = invited().with(OperatorStatus.ACTIVE, approverSince = later)

                operator.approver shouldBe true
                operator.countsApprovalAt(later.plusMillis(1)) shouldBe true
                operator.countsApprovalAt(later) shouldBe false
                operator.countsApprovalAt(NOW.plusSeconds(1)) shouldBe false
                invited().with(OperatorStatus.ACTIVE, approverSince = null).run {
                    approver shouldBe false
                    countsApprovalAt(later.plusSeconds(1)) shouldBe false
                }
                invited().approver shouldBe false
            }
        }

        context("a display name") {
            test("is trimmed and may use any script") {
                Operator.displayName("  Ada Lovelace ") shouldBe "Ada Lovelace"
                Operator.displayName("\u5C71\u7530 \u592A\u90CE") shouldBe "\u5C71\u7530 \u592A\u90CE"
            }

            test("counts characters, not UTF-16 units") {
                val emoji = "\uD83D\uDE00".repeat(80)

                Operator.displayName(emoji) shouldBe emoji
            }

            listOf(
                "empty" to "",
                "blank" to "   ",
                "81 characters" to "a".repeat(81),
                "a control character" to "Ada\u0007",
                "a new line" to "Ada\nLovelace",
                "a right-to-left override" to "Ada\u202Eecalevol",
                "a zero-width joiner" to "Ada\u200D",
                "a line separator" to "Ada\u2028Lovelace",
                "a private use character" to "Ada\uE000",
                "a lone surrogate" to "Ada\uD83D",
            ).forEach { (case, name) ->
                test("is refused with $case") {
                    shouldThrow<InvalidOperator> { Operator.displayName(name) }
                }
            }
        }

        test("a passkey label follows the rules of a display name") {
            Operator.label(" laptop ") shouldBe "laptop"
            shouldThrow<InvalidOperator> { Operator.label("") }.message shouldBe "A passkey label needs 1 to 80 printable characters"
        }

        context("an email") {
            test("is trimmed and lowercased") {
                Operator.email("  Ada@Ops.TEST ") shouldBe "ada@ops.test"
            }

            listOf(
                "no at sign" to "ada.ops.test",
                "two at signs" to "ada@@ops.test",
                "a space" to "ada lovelace@ops.test",
                "nothing before the at sign" to "@ops.test",
                "a control character" to "ada\u0000@ops.test",
                "a right-to-left override" to "ada\u202E@ops.test",
                "255 characters" to "a".repeat(246) + "@ops.test",
            ).forEach { (case, email) ->
                test("is refused with $case") {
                    shouldThrow<InvalidOperator> { Operator.email(email) }
                }
            }
        }

        context("a domain of an email") {
            val domains = setOf("ops.test", "corp.example")

            test("is the part after the at sign, compared in lower case") {
                Operator.emailIn(" Ada@OPS.Test ", domains) shouldBe true
                Operator.emailIn("ada@corp.example", domains) shouldBe true
            }

            test("is matched exactly, so neither a subdomain nor a longer name passes") {
                listOf("ada@sub.ops.test", "ada@evilops.test", "ada@ops.test.evil", "ada@other.test").forEach {
                    Operator.emailIn(it, domains) shouldBe false
                }
            }

            test("needs a valid address first") {
                shouldThrow<InvalidOperator> { Operator.emailIn("ada@@ops.test", domains) }
            }
        }

        test("an invitation validates both the name and the address") {
            shouldThrow<InvalidOperator> { invited(displayName = "") }
            shouldThrow<InvalidOperator> { invited(email = "nobody") }
            invited(email = "Ada@OPS.test").email shouldBe "ada@ops.test"
        }

        test("the user handle of a passkey is the operator id and holds nothing else") {
            val id = UUID.fromString("01234567-89ab-cdef-0123-456789abcdef")

            Operator.userHandle(id).toList() shouldBe
                listOf(0x01, 0x23, 0x45, 0x67, 0x89, 0xab, 0xcd, 0xef, 0x01, 0x23, 0x45, 0x67, 0x89, 0xab, 0xcd, 0xef).map(Int::toByte)
        }

        test("a passkey belongs to the operator whose handle it sends") {
            val owner = UUID.randomUUID()
            val passkey =
                OperatorPasskey(UUID.randomUUID(), owner, byteArrayOf(1), byteArrayOf(2), 0, false, false, null, NOW, lastUsedAt = null)

            passkey.isOwnedBy(Operator.userHandle(owner)) shouldBe true
            passkey.isOwnedBy(Operator.userHandle(UUID.randomUUID())) shouldBe false
            passkey.isOwnedBy(null) shouldBe false
        }
    })
