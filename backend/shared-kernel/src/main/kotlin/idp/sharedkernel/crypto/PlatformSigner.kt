package idp.sharedkernel.crypto

/** Signs with keys of the IdP itself, which never leave the KMS. What a URI names is one ECDSA P-256 key for good. */
interface PlatformSigner {
    /** The 64 bytes of `ES256` over [message], not the DER most libraries give. */
    fun sign(
        keyUri: String,
        message: ByteArray,
    ): ByteArray

    fun publicKey(keyUri: String): P256PublicKey
}

/** A deployment that moves to another KMS lists keys of both until the products read the new one. */
class PlatformSignerRouter(
    private val adapters: Map<String, PlatformSigner>,
) : PlatformSigner {
    override fun sign(
        keyUri: String,
        message: ByteArray,
    ): ByteArray = adapters.adapterOf(keyUri).sign(keyUri, message)

    override fun publicKey(keyUri: String): P256PublicKey = adapters.adapterOf(keyUri).publicKey(keyUri)

    internal fun requireAdapter(keyUri: String) {
        adapters.adapterOf(keyUri)
    }
}
