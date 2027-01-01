package idp.identity.application

object IdentityEvents {
    const val AGGREGATE = "user"
    const val INVITED = "user.invited"
    const val PASSWORD_RESET_REQUESTED = "user.password_reset_requested"
    const val EMAIL_CHANGE_REQUESTED = "user.email_change_requested"
    const val EMAIL_CHANGED = "user.email_changed"

    /** A new way to log in, which its owner hears of by mail, because it may not have been them. */
    const val PASSKEY_REGISTERED = "user.passkey_registered"
    const val TOTP_ENROLLED = "user.totp_enrolled"

    /** Told to their owner by mail as well: whoever reads the mailbox or administers the tenant may have done it. */
    const val PASSWORD_RESET = "user.password_reset"
    const val MFA_RESET = "user.mfa_reset"

    /** What a service knows of the user changed: the name, the username, the address of one who was only invited, or whether they are blocked. */
    const val CHANGED = "user.changed"

    /** `worker` writes the IDs to the erasure journal, which a restore of the database does not roll back. */
    const val ERASED = "user.erased"
}

object GroupEvents {
    const val AGGREGATE = "group"

    /** Once for each call, however many came or went. A group that was deleted lost all of them. */
    const val MEMBERS_CHANGED = "group.members_changed"
}
