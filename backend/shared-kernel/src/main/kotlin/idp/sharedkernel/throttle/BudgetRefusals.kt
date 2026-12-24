package idp.sharedkernel.throttle

import java.time.Duration

/** Hears every refusal by a budget of a tenant, in the scope of the refused request. */
fun interface BudgetRefusals {
    fun refused(
        budget: ThrottleBudget,
        steps: ThrottleSteps,
    )

    companion object {
        val NONE = BudgetRefusals { _, _ -> }
    }
}

enum class GateClaim {
    /** This call set the key. */
    CLAIMED,

    /** The key was set already, by this instance or another. */
    TAKEN,

    /** The store could not tell, so nobody claims. */
    UNAVAILABLE,
}

/** A key that one caller of all instances sets, and that stays set for a period. */
fun interface ThrottleGate {
    fun claim(
        key: String,
        period: Duration,
    ): GateClaim
}
