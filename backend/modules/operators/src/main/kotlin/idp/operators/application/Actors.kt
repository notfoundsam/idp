package idp.operators.application

import idp.sharedkernel.audit.Actor
import java.util.UUID

internal fun actorOf(operatorId: UUID) = Actor.Operator(operatorId.toString())

/** An operator is named by its id, so any other name, such as a run of the CLI, names no operator. */
internal fun operatorIdOf(name: String): UUID? = runCatching { UUID.fromString(name) }.getOrNull()
