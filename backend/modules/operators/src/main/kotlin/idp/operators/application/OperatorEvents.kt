package idp.operators.application

object OperatorEvents {
    const val AGGREGATE = "operator"

    /** `worker` mails the operator a link to enrol a passkey. */
    const val ENROLMENT_REQUESTED = "operator.enrolment_requested"

    const val CHANGE_AGGREGATE = "operator_change"

    /** Available from the change's `effective_at`, when `worker` applies it if it is still scheduled at the event's version. */
    const val CHANGE_DUE = "operator_change.due"
}
