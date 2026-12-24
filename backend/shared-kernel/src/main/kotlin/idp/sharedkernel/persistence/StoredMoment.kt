package idp.sharedkernel.persistence

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Postgres keeps microseconds, so a moment handed back equals the one it stored. */
fun Clock.stored(): Instant = instant().truncatedTo(ChronoUnit.MICROS)
