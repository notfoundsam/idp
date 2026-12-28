import assert from 'node:assert/strict'
import { createHash, generateKeyPairSync, sign } from 'node:crypto'
import { test } from 'node:test'
import { tokenCheck } from './token.mjs'

const AUDIENCE = 'https://wiki.example/scim/v2'
const ACME = 'https://acme.idp.test'
const NOW = 1_800_000_000

function signingKey(curve = 'P-256') {
  const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: curve })
  const { kty, crv, x, y } = publicKey.export({ format: 'jwk' })
  const kid = createHash('sha256').update(JSON.stringify({ crv, kty, x, y })).digest('base64url')
  return { privateKey, jwk: { kid, kty, crv, x, y, alg: 'ES256', use: 'sig' } }
}

const part = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')

function token(key, { header = {}, claims = {} } = {}) {
  const content = `${part({ alg: 'ES256', typ: 'JWT', kid: key.jwk.kid, ...header })}.${part({ iss: ACME, aud: AUDIENCE, iat: NOW, exp: NOW + 300, ...claims })}`
  return `Bearer ${content}.${sign('sha256', Buffer.from(content), { key: key.privateKey, dsaEncoding: 'ieee-p1363' }).toString('base64url')}`
}

function product(...keys) {
  const state = { keys, asked: [], seconds: NOW }
  const tenantOf = tokenCheck({
    audience: AUDIENCE,
    serves: (origin) => origin === ACME,
    keysOf: async (origin) => {
      state.asked.push(origin)
      return { keys: state.keys.map((it) => it.jwk) }
    },
    now: () => state.seconds * 1000,
  })
  return { state, tenantOf }
}

test('a token of the IdP names the tenant, and its keys are read once', async () => {
  const key = signingKey()
  const { state, tenantOf } = product(signingKey(), key)
  for (let i = 0; i < 3; i++) assert.equal(await tenantOf(token(key)), ACME)
  assert.deepEqual(state.asked, [ACME])
})

test('everything else is refused', async () => {
  const key = signingKey()
  const stranger = signingKey()
  const { tenantOf } = product(key)
  const good = token(key)
  const refused = {
    'no header': undefined,
    'another scheme': good.replace('Bearer', 'Basic'),
    'no token': 'Bearer x',
    'four parts': `${good}.x`,
    'no JSON': 'Bearer a.b.c',
    'JSON that is no object': `Bearer ${part(null)}.${part(null)}.x`,
    'a token without a signature': `Bearer ${part({ alg: 'none' })}.${part({ iss: ACME, aud: AUDIENCE, iat: NOW, exp: NOW + 60 })}.x`,
    'another algorithm': token(key, { header: { alg: 'HS256' } }),
    'a key of somebody else': token(stranger),
    'a signature of somebody else': token(stranger, { header: { kid: key.jwk.kid } }),
    'another product': token(key, { claims: { aud: 'https://board.example/scim/v2' } }),
    'several products': token(key, { claims: { aud: [AUDIENCE, 'https://board.example/scim/v2'] } }),
    'a tenant the product does not serve': token(key, { claims: { iss: 'https://evil.example' } }),
    'no tenant': token(key, { claims: { iss: undefined } }),
    'a long life': token(key, { claims: { exp: NOW + 301 } }),
    'no times': token(key, { claims: { iat: undefined, exp: undefined } }),
    'the past': token(key, { claims: { iat: NOW - 400, exp: NOW - 100 } }),
    'the future': token(key, { claims: { iat: NOW + 100, exp: NOW + 200 } }),
  }
  for (const [what, authorization] of Object.entries(refused)) assert.equal(await tenantOf(authorization), null, what)
})

test('nobody is asked for keys before the issuer is known to be a tenant', async () => {
  const { state, tenantOf } = product(signingKey())
  await tenantOf(token(signingKey(), { claims: { iss: 'https://evil.example' } }))
  assert.deepEqual(state.asked, [])
})

test('a new key is read when it first signs, and a flood of unknown ones asks the IdP rarely', async () => {
  const [old, next] = [signingKey(), signingKey()]
  const { state, tenantOf } = product(old)
  await tenantOf(token(old))
  state.keys = [next, old]
  assert.equal(await tenantOf(token(next)), null)
  state.seconds += 31
  assert.equal(await tenantOf(token(next)), ACME)
  for (let i = 0; i < 5; i++) assert.equal(await tenantOf(token(signingKey())), null)
  assert.equal(state.asked.length, 2)
})

test('a key the IdP took back is forgotten after five minutes', async () => {
  const key = signingKey()
  const { state, tenantOf } = product(key)
  await tenantOf(token(key))
  state.keys = [signingKey()]
  state.seconds += 299
  assert.equal(await tenantOf(token(key)), ACME)
  state.seconds += 2
  assert.equal(await tenantOf(token(key)), null)
})
