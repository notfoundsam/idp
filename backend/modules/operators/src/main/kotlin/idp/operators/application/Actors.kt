package idp.operators.application

import idp.sharedkernel.audit.Actor
import java.util.UUID

internal fun actorOf(operatorId: UUID) = Actor.Operator(operatorId.toString())
