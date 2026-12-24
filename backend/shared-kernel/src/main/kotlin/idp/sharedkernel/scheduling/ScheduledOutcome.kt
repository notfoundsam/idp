package idp.sharedkernel.scheduling

/** What a run of `worker` did with an operator change or a tenant request that waited for its time. */
enum class ScheduledOutcome {
    APPLIED,
    FAILED,

    /** It was vetoed, already applied or failed, or moved on to another version since the event was published. */
    SKIPPED,
}
