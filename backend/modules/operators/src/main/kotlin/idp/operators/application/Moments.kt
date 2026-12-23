package idp.operators.application

import idp.sharedkernel.audit.Actor
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Postgres keeps microseconds, so a moment handed back equals the one it stored. */
internal fun Clock.stored(): Instant = instant().truncatedTo(ChronoUnit.MICROS)

internal fun actorOf(operatorId: UUID) = Actor.Operator(operatorId.toString())
