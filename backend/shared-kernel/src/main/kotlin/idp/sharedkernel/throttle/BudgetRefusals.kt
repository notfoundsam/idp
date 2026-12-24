package idp.sharedkernel.throttle

/** Hears every refusal by a budget of a tenant, in the scope of the refused request. */
fun interface BudgetRefusals {
    fun refused(
        budget: ThrottleBudget,
        steps: ThrottleSteps,
    )
}
