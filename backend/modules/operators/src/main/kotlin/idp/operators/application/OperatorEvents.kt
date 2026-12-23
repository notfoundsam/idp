package idp.operators.application

object OperatorEvents {
    const val AGGREGATE = "operator"

    /** `worker` mails the operator a link to enrol a passkey. */
    const val ENROLMENT_REQUESTED = "operator.enrolment_requested"
}
