import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { test } from 'node:test'
import { fakeIdp, signingKey } from './fake-idp.mjs'
import { serviceProviderOf } from './saml.mjs'

const HOST = 'release-smoke.idp.test'
const SECRET = 'test/canary/login'
const SP = serviceProviderOf(readFileSync(new URL('./smoke-sp-metadata.xml', import.meta.url), 'utf8'))
const USER = { login: 'canary@release-smoke.test', password: 'correct-password', totpSecret: 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP' }
const ENV = { CANARY_HOST: HOST, CANARY_LOGIN_SECRET: SECRET }

// The SDK of the Lambda runtime, which is not installed here: the hook stands in for it and counts who asks for it.
const sdk = { imports: 0 }
registerHooks({
  resolve(specifier, context, next) {
    if (specifier !== '@aws-sdk/client-secrets-manager') return next(specifier, context)
    sdk.imports += 1
    return { url: 'fake:secrets-manager', shortCircuit: true }
  },
  load(url, context, next) {
    if (url !== 'fake:secrets-manager') return next(url, context)
    const source = `
      export class GetSecretValueCommand { constructor(input) { this.input = input } }
      export class SecretsManagerClient { async send(command) { return { SecretString: globalThis.fakeSecrets[command.input.SecretId] } } }`
    return { format: 'module', source, shortCircuit: true }
  },
})
const { canary, handler } = await import('./canary.mjs')
const importsOfTheModule = sdk.imports

function run({ idp: options = {}, secret = JSON.stringify(USER), env = ENV, fetch } = {}) {
  let at = Date.parse('2026-11-10T00:00:10Z')
  const now = () => at
  const wait = async (ms) => {
    at += ms
  }
  const idp = fakeIdp({ host: HOST, sp: SP, user: USER, now, ...options })
  const lines = []
  const agents = []
  const read = []
  const secrets = {
    read: async (id) => {
      read.push(id)
      if (secret instanceof Error) throw secret
      return secret
    },
  }
  const recorded = (url, init) => {
    agents.push(init.headers['User-Agent'])
    return (fetch ?? idp.fetch)(url, init)
  }
  const result = canary({ env, secrets, fetch: recorded, now, wait, log: (it) => lines.push(it) })()
  return { result, idp, lines, agents, read }
}

// Neither the log nor the error that Lambda logs may hold what signs the user in.
function assertNoSecrets(lines, idp, failure) {
  const written = [...lines, failure?.message ?? '', failure?.stack ?? ''].join('\n')
  for (const value of [USER.password, USER.totpSecret, ...idp.state.totps]) assert.ok(!written.includes(value), written)
}

async function failureOf(options, expected) {
  const it = run(options)
  let failure
  await assert.rejects(it.result, (thrown) => {
    failure = thrown
    return expected.test(thrown.message)
  })
  assertNoSecrets(it.lines, it.idp, failure)
  return it
}

test('the module loads without the SDK of the Lambda runtime', () => {
  assert.equal(importsOfTheModule, 0)
})

test('the canary signs in with the login of its secret and names itself in every request', async () => {
  const { result, idp, lines, agents, read } = run({ idp: { version: '2026.1.1.1' } })
  await result
  assert.deepEqual(read, [SECRET])
  assert.equal(idp.state.requests[0].issuer, SP.entityId)
  assert.match(idp.state.calls.at(-1), /^GET \/saml\/resume\//)
  assert.equal(agents.length, idp.state.calls.length)
  assert.deepEqual([...new Set(agents)], ['idp-canary'])
  assert.match(lines.at(-1), /the synthetic user reached/)
  assertNoSecrets(lines, idp)
})

test('a Response with a broken signature throws', async () => {
  const changed = await failureOf({ idp: { tamper: (xml) => xml.replace('name-id-of-the-user', 'name-id-of-another') } }, /does not match/)
  assert.match(changed.lines.at(-1), /^FAIL at GET \/saml\/resume\/.*does not match/)
  await failureOf({ idp: { metadataKeys: [signingKey()] } }, /does not verify with a certificate/)
})

test('a refused login throws and the log names the step', async () => {
  const password = await failureOf({ secret: JSON.stringify({ ...USER, password: 'wrong-password' }) }, /refused the password/)
  assert.match(password.lines.at(-1), /^FAIL at POST \/api\/flows\/[^/]+\/password: /)
  assert.ok(password.lines.every((it) => !it.includes('wrong-password')))

  const code = await failureOf({ secret: JSON.stringify({ ...USER, totpSecret: 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ' }) }, /TOTP code of the synthetic user twice/)
  assert.match(code.lines.at(-1), /^FAIL at POST \/api\/flows\/[^/]+\/totp: /)
  assert.equal(code.idp.state.totps.length, 2)
  assert.ok(code.lines.every((it) => !it.includes('GEZDGNBV')))

  await failureOf({ idp: { locked: true } }, /answer 410/)
  await failureOf({ idp: { accept: false } }, /refused the AuthnRequest/)
})

test('a request that reaches no server throws and the log names it', async () => {
  const fetch = async () => {
    throw new TypeError('fetch failed')
  }
  const { lines } = await failureOf({ fetch }, /fetch failed/)
  assert.deepEqual(lines, ['FAIL at GET /saml/metadata: fetch failed'])
})

test('a missing or malformed secret throws before anything is sent', async () => {
  const absent = Object.assign(new Error("Secrets Manager can't find the specified secret."), { name: 'ResourceNotFoundException' })
  const cases = [
    [absent, /can't find the specified secret/],
    [null, /The secret test\/canary\/login holds no JSON/],
    [`password=${USER.password} totpSecret=${USER.totpSecret}`, /holds no JSON/],
    [JSON.stringify({ login: USER.login, password: USER.password }), /misses totpSecret/],
    ['null', /misses login, password, totpSecret/],
  ]
  for (const [value, expected] of cases) {
    const { idp, lines } = await failureOf({ secret: value }, expected)
    assert.deepEqual(idp.state.calls, [])
    assert.match(lines.at(-1), /^FAIL at the login secret: /)
  }
})

test('a function without its environment throws and reads no secret', async () => {
  for (const name of Object.keys(ENV)) {
    const { read, lines } = await failureOf({ env: { ...ENV, [name]: '' } }, new RegExp(`${name} is not set`))
    assert.deepEqual(read, [])
    assert.match(lines.at(-1), /^FAIL at the configuration: /)
  }
})

test('the handler of the function reads the secret with the SDK of the runtime', async (t) => {
  const idp = fakeIdp({ host: HOST, sp: SP, user: USER, now: Date.now })
  t.mock.method(globalThis, 'fetch', idp.fetch)
  const logged = t.mock.method(console, 'log', () => {})
  Object.assign(process.env, ENV)
  globalThis.fakeSecrets = { [SECRET]: JSON.stringify(USER) }
  t.after(() => {
    for (const name of Object.keys(ENV)) delete process.env[name]
    delete globalThis.fakeSecrets
  })

  await handler({ source: 'aws.scheduler' }, {})

  assert.equal(sdk.imports, 1)
  assert.match(idp.state.calls.at(-1), /^GET \/saml\/resume\//)
  assertNoSecrets(logged.mock.calls.map((it) => it.arguments.join(' ')), idp)
})
