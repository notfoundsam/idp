package idp.sharedkernel.throttle

private const val FULL_SIZE = 10_000L
private const val FLOOR_USERS = 200L

/**
 * What sizes the budget of unknown devices of a tenant: its invited and active [users], and whether it lets `USER` log in with a
 * password alone. Such a login trusts no browser, so in that tenant the users of that role log in from unknown devices only.
 */
data class TenantSize(
    val users: Long,
    val singleFactor: Boolean = false,
)

/** The size of the current tenant. */
fun interface TenantUsers {
    fun size(): TenantSize
}

/**
 * Unknown devices of a tenant get ⌈capacity × f⌉ with f = clamp(users / 10,000, 0.02, 1). A tenant of 30 people needs no
 * thousand guesses a minute from browsers none of them used before, and the floor of 2 % keeps a few logins open for new devices.
 * A tenant that lets users log in with a single factor keeps the whole capacity: its users never become known, and the small
 * budget would let a few addresses lock them all out.
 */
object UnknownBudget {
    fun scale(
        limit: ThrottleLimit,
        size: TenantSize,
    ): ThrottleLimit {
        if (size.singleFactor) return limit
        val counted = size.users.coerceIn(FLOOR_USERS, FULL_SIZE)
        return limit.copy(capacity = (Math.multiplyExact(limit.capacity, counted) + FULL_SIZE - 1) / FULL_SIZE)
    }
}
