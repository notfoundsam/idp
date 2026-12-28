// How a product checks that a SCIM call comes from the IdP, as docs/product-scim.md says. Needs nothing but Node.
import { createPublicKey, verify } from 'node:crypto'

const MAX_LIFETIME_SECONDS = 300
const SKEW_SECONDS = 30
const KEYS_LIVE_MS = 5 * 60 * 1000
const ASK_AGAIN_MS = 30 * 1000

/**
 * `audience` is the SCIM URL of the product as the catalog holds it, without a slash at the end. `serves` tells whether the product
 * serves the tenant with this origin, and `keysOf` reads `<origin>/api/product/keys`. The answer is the origin of the tenant the call is
 * for, or null: every account it names belongs to that tenant alone.
 */
export function tokenCheck({ audience, serves, keysOf, now = Date.now }) {
  let keys = []
  let readAt = -Infinity

  async function keyOf(kid, issuer) {
    const known = keys.find((it) => it.kid === kid)
    const age = now() - readAt
    if (known !== undefined && age < KEYS_LIVE_MS) return known
    // A made-up kid must not make the product ask the IdP at every call.
    if (known === undefined && age < ASK_AGAIN_MS) return undefined
    keys = (await keysOf(issuer)).keys
    readAt = now()
    return keys.find((it) => it.kid === kid)
  }

  return async function tenantOf(authorization) {
    const [header, claims, signature, ...rest] = /^Bearer (\S+)$/i.exec(authorization ?? '')?.[1].split('.') ?? []
    if (signature === undefined || rest.length > 0) return null
    let head
    let body
    try {
      head = JSON.parse(Buffer.from(header, 'base64url'))
      body = JSON.parse(Buffer.from(claims, 'base64url'))
    } catch {
      return null
    }
    if (head?.alg !== 'ES256' || typeof head.kid !== 'string') return null
    // Before anything is read from there: an issuer nobody checked could name a server of the caller, with keys of the caller.
    if (typeof body?.iss !== 'string' || !serves(body.iss)) return null
    const key = await keyOf(head.kid, body.iss)
    if (key === undefined || key.kty !== 'EC' || key.crv !== 'P-256') return null
    const signed = verify(
      'sha256',
      Buffer.from(`${header}.${claims}`),
      { key: createPublicKey({ key, format: 'jwk' }), dsaEncoding: 'ieee-p1363' },
      Buffer.from(signature, 'base64url'),
    )
    if (!signed || body.aud !== audience) return null
    const seconds = now() / 1000
    if (!Number.isInteger(body.iat) || !Number.isInteger(body.exp) || body.exp - body.iat > MAX_LIFETIME_SECONDS) return null
    if (body.iat > seconds + SKEW_SECONDS || body.exp < seconds - SKEW_SECONDS) return null
    return body.iss
  }
}
