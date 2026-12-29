// The calls of a local product to the IdP, and the token it signs for them, as docs/product-api.md says.
import { createECDH, createHash, createPrivateKey, sign } from 'node:crypto'
import { request as call } from 'node:http'

const TIMEOUT_MS = 5000
const TOKEN_SECONDS = 60
const MAX_ANSWER = 1024 * 1024

const base64Url = (value) => Buffer.from(value).toString('base64url')

/**
 * The container knows neither the name of a tenant nor the certificate of its address, so it asks `app` itself and names the host,
 * with the address of the caller that Traefik would add.
 */
export function idpAt(app) {
  return (origin, path, { method = 'GET', headers = {}, body } = {}) =>
    new Promise((resolve, reject) => {
      const content = body === undefined ? undefined : Buffer.from(JSON.stringify(body))
      const sent = { Host: new URL(origin).host, 'CloudFront-Viewer-Address': '203.0.113.20:50000', ...headers }
      if (content !== undefined) Object.assign(sent, { 'Content-Type': 'application/json', 'Content-Length': content.length })
      const asked = call(new URL(path, app), { method, headers: sent, timeout: TIMEOUT_MS }, async (answer) => {
        try {
          let text = ''
          for await (const chunk of answer) {
            text += chunk
            if (text.length > MAX_ANSWER) throw new Error('The IdP answers too much')
          }
          resolve({ status: answer.statusCode, text })
        } catch (error) {
          reject(error)
        }
      })
      asked.on('timeout', () => asked.destroy(new Error('The IdP does not answer')))
      asked.on('error', reject)
      asked.end(content)
    })
}

/**
 * The private key is the hash of a phrase, so it opens nothing outside a local environment. `LocalSeed` of `worker` registers the
 * public one. A real product keeps its key in a KMS.
 */
export function keyOf(phrase) {
  const ecdh = createECDH('prime256v1')
  const secret = createHash('sha256').update(phrase).digest()
  ecdh.setPrivateKey(secret)
  const point = ecdh.getPublicKey()
  const [x, y] = [base64Url(point.subarray(1, 33)), base64Url(point.subarray(33))]
  const key = createPrivateKey({ key: { kty: 'EC', crv: 'P-256', d: base64Url(secret), x, y }, format: 'jwk' })
  return { key, kid: base64Url(createHash('sha256').update(JSON.stringify({ crv: 'P-256', kty: 'EC', x, y })).digest()) }
}

export function tokenFor({ key, kid }, product, origin, now = Date.now()) {
  const at = Math.floor(now / 1000)
  const content = [{ alg: 'ES256', kid }, { iss: product, aud: origin, iat: at, exp: at + TOKEN_SECONDS }].map((it) => base64Url(JSON.stringify(it))).join('.')
  return `${content}.${base64Url(sign('sha256', Buffer.from(content), { key, dsaEncoding: 'ieee-p1363' }))}`
}
