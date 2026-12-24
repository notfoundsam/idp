package idp.sharedkernel.persistence

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class StoredMomentTest :
    FunSpec({
        test("a stored moment keeps microseconds and drops nanoseconds, as Postgres does") {
            val clock = Clock.fixed(Instant.parse("2026-12-24T10:15:30.123456789Z"), ZoneOffset.UTC)

            clock.stored() shouldBe Instant.parse("2026-12-24T10:15:30.123456Z")
        }
    })
