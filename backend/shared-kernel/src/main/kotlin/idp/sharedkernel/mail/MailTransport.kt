package idp.sharedkernel.mail

/** Sends a finished MIME message from one address to others. It throws when the message was not taken. */
fun interface MailTransport {
    fun send(
        from: String,
        to: List<String>,
        message: ByteArray,
    )
}
