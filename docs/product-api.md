# Product API

How the backend of one of our products brings its users to a tenant of the IdP, and lets them go. The contract is `contracts/openapi/product.yaml`, the decisions are in [ADR-017](adr/017-product-catalog.md).

The users then sign in to the product through SAML, as to any other service. This API only says who may. [product-scim.md](product-scim.md) is the other direction: the IdP tells the product who is there, and who left.

## Before the first call

1. Create an ECDSA P-256 key pair for the product and keep the private key in its backend. A key in AWS KMS (`ECC_NIST_P256`, `SIGN_VERIFY`) never leaves it. Use the key for these tokens alone, and another one per environment.
2. Give the public key to an operator as PEM, from `openssl pkey -in key.pem -pubout` or `GetPublicKey` of KMS. The operator registers the product, or adds the key to it, in `ops`. Either waits for the approvals of other operators and a delay of 24 hours.
3. Take the ID of the product and the `kid` of the key from its page in `ops`. The `kid` is the thumbprint of RFC 7638, so a JWK library counts the same one.
4. A tenant gets the product through its tenant request. Until then every call for it answers `403`.

## The token

Each call carries `Authorization: Bearer <JWT>`, which the backend signs itself:

| Part | Value |
|---|---|
| Header `alg` | `ES256`, nothing else is accepted |
| Header `kid` | The `kid` of the key |
| `iss` | The ID of the product |
| `aud` | The origin of the tenant alone, such as `https://acme.example.com`, without a slash at the end |
| `iat`, `exp` | Seconds since 1970, at most 5 minutes apart. The clocks may differ by 30 seconds |

```js
import { createPrivateKey, sign } from 'node:crypto'

const part = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')

function token(origin) {
  const now = Math.floor(Date.now() / 1000)
  const content = `${part({ alg: 'ES256', kid: KID })}.${part({ iss: PRODUCT_ID, aud: origin, iat: now, exp: now + 60 })}`
  const signature = sign('sha256', Buffer.from(content), { key: createPrivateKey(PRIVATE_KEY), dsaEncoding: 'ieee-p1363' })
  return `${content}.${signature.toString('base64url')}`
}
```

A JWT wants the signature as the two numbers side by side, 64 bytes. `Sign` of KMS with `ECDSA_SHA_256` answers DER, so convert it.

Sign a short token for each call or for a few calls in a row, and never send one to another host than the one in `aud`. Whoever copies a token can use it until it ends.

## Calls

The host is the domain of the tenant.

```http
PUT /api/product/users
{"email": "ada@acme.example", "name": "Ada Lovelace"}
```

- `201`: the tenant had nobody with this login. The user is created with the role `USER` and gets a mail with an invitation.
- `200`: the user was there. Name, role and status stay as they are.

Both give access to the product and answer `{"subject": "…", "status": "INVITED"}`. Keep the `subject`: it is the NameID of every SAML response about this user, it never changes, and another product gets another one. Know the user by it and never by the address or the username, which can change in the IdP.

Somebody without an email has a `username` in place of it, never both in one call:

```http
PUT /api/product/users
{"username": "00123", "name": "Flora Floor"}
```

- It has 1 to 64 letters A to Z, digits, `.`, `_` and `-`, the first a letter or a digit. Case does not matter, leading zeros do.
- **Send the one the customer uses in the IdP,** such as the staff number, and never a number of your own. A mailbox proves who is meant, a number does not: whoever has it in the IdP already is given access to your product.
- No mail leaves. An admin of the tenant hands the new user a QR code, and no answer to you holds it. So tell the customer that somebody waits for one.

A user who is `BLOCKED` stays blocked, and only an admin of the tenant changes that.

Repeat the call as often as you like. It sends another mail only when the invitation ran out, after 72 hours, and nobody accepted it.

```http
DELETE /api/product/users/{subject}
```

`204` takes the access to this product away, also when it was gone already. The user stays in the tenant and in its other services, and an open session of the product is the product's own to end. Giving access again brings back the same `subject`.

An admin of the tenant can give and take the access too, and the product hears of it only over [SCIM](product-scim.md), where it takes that and the admin turned it on. The admin can also let a whole group into the product. A member of it still gets in after your `DELETE`, because that is the decision of the admin and not of the product.

## Other answers

| Answer | Meaning | What to do |
|---|---|---|
| `400` | The body is malformed or names a field the contract does not | Fix the call |
| `401` | The token does not hold. The answer does not say why, the security log of the IdP does | Check the key, `aud` and the clock |
| `403` `product_not_enabled` | The tenant does not hold the product, or an operator suspended it | Stop calling for this tenant, an operator decides |
| `403` or `404` without a body | The tenant is suspended or does not exist | The same |
| `404` on `DELETE` | The product knows nobody by this subject here | Nothing to do |
| `409` `user_limit_reached` | The plan of the tenant holds no more users | Tell the customer. Existing users are not affected |
| `409` without a body | Two changes of one user met | Repeat |
| `411` | The body came in chunks | Send `Content-Length` |
| `422` | The body names no login or both, the address or the username is none, or the name is empty, over 200 characters or holds control characters | Fix the data |
| `429` | Over a limit | Wait for `Retry-After` seconds |
| `503` | The tenant holds the product, but its service is not there: it is on its way for some seconds after an approval, or the tenant connected the same entity ID itself | Wait for `Retry-After` seconds. If it lasts, ask an operator |

A call that got no answer or a `5xx` can be repeated as it is.

## Pace

A product makes 600 calls of each kind a minute in one tenant, so 10,000 users take about 17 minutes. The edge also counts all calls of one address, over all tenants, and stops it at 10,000 in 5 minutes. So bring at most three tenants at full speed at once from one address, and spread the rest.

## Another key

A product holds two keys. Add the new one in `ops`, wait until it is there, sign with it, then have an operator revoke the old one. A revoked key stops working within 30 seconds. When a key leaked, revoke it first: that works at once and needs no approval.
