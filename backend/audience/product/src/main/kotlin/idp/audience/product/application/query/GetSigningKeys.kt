package idp.audience.product.application.query

import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.crypto.P256PublicKey
import idp.sharedkernel.crypto.SigningKeys

/** What a product checks the calls of the IdP with. Public, as a product fetches the keys before it can trust anything. */
class GetSigningKeys : Query<List<P256PublicKey>>

class GetSigningKeysHandler(
    private val keys: SigningKeys,
) : MessageHandler<GetSigningKeys, List<P256PublicKey>> {
    override val messageType = GetSigningKeys::class

    override fun handle(message: GetSigningKeys): List<P256PublicKey> = keys.published()
}
