package idp.sharedkernel.throttle

private const val FULL_SIZE = 10_000L
private const val FLOOR_USERS = 200L

/** Invited and active users of the current tenant. */
fun interface TenantUsers {
    fun count(): Long
}

/**
 * Unknown devices of a tenant get ⌈capacity × f⌉ with f = clamp(users / 10,000, 0.02, 1). A tenant of 30 people needs no
 * thousand guesses a minute from browsers none of them used before, and the floor of 2 % keeps a few logins open for new devices.
 */
object UnknownBudget {
    fun scale(
        limit: ThrottleLimit,
        users: Long,
    ): ThrottleLimit {
        val counted = users.coerceIn(FLOOR_USERS, FULL_SIZE)
        return limit.copy(capacity = (Math.multiplyExact(limit.capacity, counted) + FULL_SIZE - 1) / FULL_SIZE)
    }
}
