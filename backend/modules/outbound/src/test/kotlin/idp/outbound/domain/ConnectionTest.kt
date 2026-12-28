package idp.outbound.domain

import idp.outbound.application.ConnectionNotChecked
import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.domain.ServiceUrl
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val NOW: Instant = Instant.parse("2027-01-01T00:00:00Z")
private val URL = checkNotNull(ServiceUrl.parse("https://service.example.com/scim"))
private val OTHER = checkNotNull(ServiceUrl.parse("https://other.example.com/scim"))

class ConnectionTest :
    FunSpec({
        fun running() =
            Connection(UUID.randomUUID()).apply {
                connect(URL, byteArrayOf(1))
                checked(patches = true, NOW)
                enable()
            }

        test("runs only after its address answered") {
            val connection = Connection(UUID.randomUUID()).apply { connect(URL, byteArrayOf(1)) }

            shouldThrow<ConnectionNotChecked> { connection.enable() }
            connection.checkFailed(ProvisioningProblem.UNAUTHORIZED, NOW)
            shouldThrow<ConnectionNotChecked> { connection.enable() }
            connection.checked(patches = false, NOW)
            connection.enable()
            connection.enabled shouldBe true
            connection.problem.shouldBeNull()
        }

        test("a new token keeps it on and its number moves, another address turns it off") {
            val connection = running()
            val turn = connection.turn

            connection.connect(URL, byteArrayOf(2)) shouldBe false
            connection.enabled shouldBe true
            connection.awaits(turn) shouldBe false
            connection.checkedAt.shouldBeNull()
            connection.connect(OTHER, byteArrayOf(2)) shouldBe true
            connection.enabled shouldBe false
        }

        test("one event is on its way however many changes come, and the turn learns of each") {
            val connection = running()

            connection.request() shouldBe true
            connection.request() shouldBe false
            connection.begin()
            connection.dirty shouldBe false
            connection.request() shouldBe false
            connection.dirty shouldBe true
        }

        test("a wait for the service is kept, one for single accounts is overtaken by a change") {
            val connection = running().apply { request() }
            connection.next()
            connection.request() shouldBe false

            connection.retry()
            val retried = connection.turn
            connection.awaits(retried) shouldBe true
            connection.request() shouldBe true
            connection.awaits(retried) shouldBe false
        }

        test("the night and an admin go past everything") {
            val connection = running().apply { request() }
            val before = connection.turn

            connection.requestNow()

            connection.awaits(before) shouldBe false
            connection.awaits(connection.turn) shouldBe true
        }

        test("a paused one asks for nothing and ends the turn under way") {
            val connection = running().apply { request() }
            val turn = connection.turn

            connection.pause()

            connection.awaits(turn) shouldBe false
            connection.awaits(connection.turn) shouldBe false
            connection.request() shouldBe false
        }

        test("waits longer each time, an hour at most, and starts over once something worked") {
            val connection = running()

            val waits = List(9) { connection.failed(ProvisioningProblem.UNREACHABLE, retryAfter = null, NOW.plusSeconds(it.toLong())) }

            waits.map { it.toMinutes() } shouldBe listOf<Long>(1, 2, 4, 8, 16, 32, 60, 60, 60)
            connection.problemSince shouldBe NOW
            connection.worked()
            connection.problemSince.shouldBeNull()
            connection.failed(problem = null, retryAfter = null, NOW) shouldBe Duration.ofMinutes(1)
            connection.problem.shouldBeNull()
        }

        test("the admins hear of a problem once it lasted a day, once, and again of the next one") {
            val connection = running()

            fun failing(at: Instant) = connection.failed(ProvisioningProblem.TLS, retryAfter = null, at).let { connection.warn(at) }

            failing(NOW) shouldBe false
            failing(NOW.plus(Duration.ofHours(23))) shouldBe false
            failing(NOW.plus(Duration.ofHours(24))) shouldBe true
            failing(NOW.plus(Duration.ofDays(3))) shouldBe false
            connection.worked()
            connection.warn(NOW.plus(Duration.ofDays(3))) shouldBe false
            failing(NOW.plus(Duration.ofDays(4))) shouldBe false
            failing(NOW.plus(Duration.ofDays(5))) shouldBe true
        }

        test("errors for single accounts are a failure of their own, until something worked or nobody is asked any more") {
            val connection = running().apply { request() }
            connection.failure().shouldBeNull()

            connection.erred(NOW)
            connection.retry()
            connection.erred(NOW.plusSeconds(60))

            connection.problem.shouldBeNull()
            connection.failure()?.run { problem to since } shouldBe (ProvisioningProblem.SERVER_ERROR to NOW)
            connection.worked()
            connection.failure().shouldBeNull()
            connection.erred(NOW)
            connection.rest()
            connection.failure().shouldBeNull()
        }

        test("what failed first is told, and a problem of a service that is left alone is none") {
            val connection = running().apply { request() }
            connection.failed(ProvisioningProblem.TLS, retryAfter = null, NOW)
            connection.erred(NOW.plusSeconds(60))
            connection.failure()?.run { problem to since } shouldBe (ProvisioningProblem.TLS to NOW)

            connection.retry()
            connection.failure()?.problem shouldBe ProvisioningProblem.SERVER_ERROR
            connection.rest()
            connection.failure().shouldBeNull()
        }

        test("a service that names a time is heard, never beyond an hour") {
            running().failed(ProvisioningProblem.THROTTLED, Duration.ofMinutes(10), NOW) shouldBe Duration.ofMinutes(10)
            running().failed(ProvisioningProblem.THROTTLED, Duration.ofSeconds(5), NOW) shouldBe Duration.ofMinutes(1)
            running().failed(ProvisioningProblem.THROTTLED, Duration.ofDays(1), NOW) shouldBe Duration.ofHours(1)
        }
    })
