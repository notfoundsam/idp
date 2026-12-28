package idp.sharedkernel.crypto

/** A tenant keeps the KMS of its KEK URI, so one deployment can hold keys of two KMS while tenants move between them. */
class KeyManagementRouter(
    private val newKeys: KeyManagementService,
    private val adapters: Map<String, KeyManagementService>,
) : KeyManagementService {
    override fun createKey(alias: String): String = newKeys.createKey(alias)

    override fun wrap(
        kekUri: String,
        plaintext: ByteArray,
    ): ByteArray = adapters.adapterOf(kekUri).wrap(kekUri, plaintext)

    override fun unwrap(
        kekUri: String,
        wrapped: ByteArray,
    ): ByteArray = adapters.adapterOf(kekUri).unwrap(kekUri, wrapped)

    override fun destroy(kekUri: String) = adapters.adapterOf(kekUri).destroy(kekUri)
}

internal fun <T : Any> Map<String, T>.adapterOf(keyUri: String): T {
    val scheme = keyUri.substringBefore("://", missingDelimiterValue = "")
    return requireNotNull(this[scheme]) { "Unsupported key URI scheme: $scheme" }
}
