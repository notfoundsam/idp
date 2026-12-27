import type { APIRequestContext, APIResponse } from '@playwright/test'
import { createECDH, createHash, createPrivateKey, sign } from 'node:crypto'
import { ACME } from './login'

const LIFETIME_SECONDS = 60

const base64Url = (value: Buffer | string) => Buffer.from(value).toString('base64url')

/**
 * The key of `Handbook`, the product `worker` seeds locally: its private half is the hash of this phrase, and `LocalSeed` holds the
 * public one. It opens nothing anywhere else.
 */
function handbookKey() {
  const ecdh = createECDH('prime256v1')
  const secret = createHash('sha256').update('local key of the product Handbook').digest()
  ecdh.setPrivateKey(secret)
  const point = ecdh.getPublicKey()
  const x = base64Url(point.subarray(1, 33))
  const y = base64Url(point.subarray(33))
  const key = createPrivateKey({ key: { kty: 'EC', crv: 'P-256', d: base64Url(secret), x, y }, format: 'jwk' })
  const kid = base64Url(createHash('sha256').update(JSON.stringify({ crv: 'P-256', kty: 'EC', x, y })).digest())
  return { key, kid }
}

/** What the backend of a product sends with each call, written out as `docs/product-api.md` says, without a library. */
export function productToken(product: string, audience = ACME): string {
  const { key, kid } = handbookKey()
  const now = Math.floor(Date.now() / 1000)
  const header = base64Url(JSON.stringify({ alg: 'ES256', kid }))
  const claims = base64Url(JSON.stringify({ iss: product, aud: audience, iat: now, exp: now + LIFETIME_SECONDS }))
  const signature = sign('sha256', Buffer.from(`${header}.${claims}`), { key, dsaEncoding: 'ieee-p1363' })
  return `${header}.${claims}.${base64Url(signature)}`
}

/** A call of the backend of the product, which has no browser and no cookies. */
export function callAsProduct(
  request: APIRequestContext,
  product: string,
  method: 'PUT' | 'DELETE',
  path: string,
  data?: object,
  audience?: string,
): Promise<APIResponse> {
  return request.fetch(`${ACME}/api/product${path}`, { method, data, headers: { Authorization: `Bearer ${productToken(product, audience)}` } })
}
