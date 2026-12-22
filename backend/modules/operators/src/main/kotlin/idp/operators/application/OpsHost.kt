package idp.operators.application

/** `ops` serves its API and pages, is the relying party of every operator passkey, and is where an enrolment link points. */
object OpsHost {
    fun of(baseDomain: String): String = "ops.$baseDomain"
}
