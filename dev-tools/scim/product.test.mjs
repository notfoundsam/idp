import assert from 'node:assert/strict'
import { createPublicKey, verify } from 'node:crypto'
import { test } from 'node:test'
import { keyOf, tokenFor } from './idp.mjs'
import { pages } from './pages.mjs'
import { product } from './product.mjs'

const ACME = 'https://acme.idp.test'
const GLOBEX = 'https://globex.idp.test'
const ORIGIN = 'https://expenses.idp.test'
const SP = { entityId: `${ORIGIN}/saml`, acs: `${ORIGIN}/acs` }
const MAIL = 'urn:oid:0.9.2342.19200300.100.1.3'

/** [answers] are what the IdP says to the product API, one after another. The SAML of the IdP is checked in infra/deploy and by e2e. */
function played({ answers = [], settings, tenants, changed, assertion = { nameId: 'subject-ada', attributes: { [MAIL]: 'ada@acme.test' } } } = {}) {
  const calls = []
  const time = { now: Date.parse('2026-12-29T00:00:00Z') }
  const made = product({
    sp: SP,
    tenantOf: async (authorization) => ({ acme: ACME, globex: GLOBEX })[authorization] ?? null,
    idp: async (origin, path, options) => {
      if (path === '/saml/metadata') return origin === ACME ? { status: 200, text: 'metadata' } : { status: 404, text: '' }
      calls.push({ origin, path, ...options })
      const { status, body } = answers.shift()
      return { status, text: body === undefined ? '' : JSON.stringify(body) }
    },
    token: async (origin) => `token for ${origin}`,
    saml: async () => ({
      identityProviderOf: () => ({ sso: `${ACME}/saml/sso` }),
      authnRequest: ({ id, forceAuthn }) => `${id} ${forceAuthn}`,
      redirectUrl: (sso, request, state) => `${sso}?state=${state}&request=${encodeURIComponent(request)}`,
      verifyResponse: (xml, { requestId }) => {
        if (xml !== 'good') throw new Error('The signature does not verify')
        assert.match(requestId, /^_/)
        return assertion
      },
    }),
    ...(settings ? { settings } : {}),
    tenants,
    changed,
    now: () => time.now,
  })
  const scim = (method, path, body = {}, { as = 'acme', filter = null } = {}) => made.scim({ method, path, filter, body, authorization: as })
  return { ...made, scim, calls, time }
}

const ada = { externalId: 'subject-ada', userName: 'ada@acme.test', displayName: 'Ada', active: true }
const good = Buffer.from('good').toString('base64')

async function login(product, response = good) {
  const { location, browser } = await product.startLogin(ACME)
  return product.finishLogin({ response, state: new URL(location).searchParams.get('state'), browser })
}

test('an account of the IdP shows with its source, its changes and each call, for its tenant alone', async () => {
  const product = played()
  const { status, body } = await product.scim('POST', '/Users', ada)
  assert.equal(status, 201)
  await product.scim('PATCH', `/Users/${body.id}`, { Operations: [{ op: 'replace', path: 'displayName', value: 'Ada L' }] })
  await product.scim('PATCH', `/Users/${body.id}`, { Operations: [{ op: 'replace', path: 'active', value: false }] })

  const state = product.stateOf(ACME)
  assert.deepEqual(state.accounts, [{ id: body.id, login: 'ada@acme.test', name: 'Ada L', subject: 'subject-ada', active: false, source: 'SCIM' }])
  assert.deepEqual(state.events.map((it) => [it.title, it.who, it.status]), [
    ['Take the access away', 'ada@acme.test', 200],
    ['Change an account', 'ada@acme.test', 200],
    ['Create an account', 'ada@acme.test', 201],
  ])
  assert.deepEqual(state.tenants, [ACME])
  assert.deepEqual(product.stateOf(GLOBEX).accounts, [])
  assert.equal((await product.scim('GET', `/Users/${body.id}`, {}, { as: 'globex' })).status, 404)

  assert.equal((await product.scim('DELETE', `/Users/${body.id}`)).status, 204)
  assert.equal(product.stateOf(ACME).events[0].who, 'ada@acme.test')
  assert.deepEqual(product.accountsOf(ACME), [])
})

test('a call without a token of the IdP changes and shows nothing', async () => {
  const product = played()
  assert.equal((await product.scim('POST', '/Users', ada, { as: 'nobody' })).status, 401)
  assert.deepEqual(product.stateOf(ACME).events, [])
})

test('an attribute the product does not keep is refused, and none reaches the prototype', async () => {
  const product = played()
  const { body } = await product.scim('POST', '/Users', ada)
  for (const path of ['__proto__', 'id', 'password']) {
    assert.equal((await product.scim('PATCH', `/Users/${body.id}`, { Operations: [{ op: 'replace', path, value: 'x' }] })).status, 400, path)
  }
  assert.equal(product.accountsOf(ACME)[0].id, body.id)
})

test('trouble answers every call of one tenant until it is turned off', async () => {
  const product = played()
  for (const [fault, status] of [['error', 500], ['token', 401], ['busy', 429], ['silent', null]]) {
    product.setFault(ACME, fault)
    assert.equal((await product.scim('POST', '/Users', ada)).status, status, fault)
    assert.equal(product.stateOf(ACME).events[0].status, status)
  }
  assert.deepEqual(product.accountsOf(ACME), [])
  assert.equal((await product.scim('GET', '/Users', {}, { as: 'globex' })).status, 200)
  product.setFault(ACME, 'none')
  assert.equal((await product.scim('POST', '/Users', ada)).status, 201)
  assert.throws(() => product.setFault(ACME, 'constructor'), /No such fault/)
})

test('a user the product brought is known by the subject, so the IdP finds the same account', async () => {
  const product = played({ answers: [{ status: 201, body: { subject: 'subject-ada', status: 'INVITED' } }, { status: 204 }] })
  await product.add(ACME, 'ada@acme.test', '')
  assert.deepEqual(product.calls[0], {
    origin: ACME,
    path: '/api/product/users',
    method: 'PUT',
    body: { email: 'ada@acme.test' },
    headers: { Authorization: `Bearer token for ${ACME}` },
  })
  assert.equal((await product.scim('POST', '/Users', ada)).status, 409)
  const found = await product.scim('GET', '/Users', {}, { filter: 'externalId eq "subject-ada"' })
  const [account] = found.body.Resources
  assert.equal(product.stateOf(ACME).accounts[0].source, 'Product API')

  await product.remove(ACME, account.id)
  assert.equal(product.calls[1].path, '/api/product/users/subject-ada')
  assert.equal(product.accountsOf(ACME)[0].active, false)
})

test('somebody without an email is brought by the username, and the IdP says who hands them a QR code', async () => {
  const product = played({ answers: [{ status: 201, body: { subject: 'subject-floor' } }, { status: 200, body: { subject: 'subject-floor' } }] })
  await product.add(ACME, '00123', 'Flora')
  await product.add(ACME, '00123', '')
  assert.deepEqual(product.calls.map((it) => it.body), [{ username: '00123', name: 'Flora' }, { username: '00123' }])
  assert.deepEqual(product.stateOf(ACME).accounts.map((it) => [it.login, it.subject, it.source]), [['00123', 'subject-floor', 'Product API']])
  const [again, first] = product.stateOf(ACME).events
  assert.match(first.says, /hands them a QR code/)
  assert.match(again.says, /knew this person already/)
})

test('an account loses the emails the IdP takes away, and never its name', async () => {
  const product = played()
  const { body } = await product.scim('POST', '/Users', { ...ada, emails: [{ value: 'ada@acme.test' }] })
  const patch = (...Operations) => product.scim('PATCH', `/Users/${body.id}`, { Operations })
  assert.equal((await patch({ op: 'replace', path: 'userName', value: '00123' }, { op: 'remove', path: 'emails' })).status, 200)
  const [account] = product.accountsOf(ACME)
  assert.equal(account.userName, '00123')
  assert.ok(!('emails' in account))
  assert.equal((await patch({ op: 'remove', path: 'userName' })).status, 400)
  assert.equal(product.accountsOf(ACME)[0].userName, '00123')
})

test('people the product had before get their subject once the IdP names them, by a call or a login', async () => {
  const product = played({ answers: [{ status: 200, body: { subject: 'subject-bob', status: 'ACTIVE' } }] })
  assert.equal(product.hire(ACME, [{ email: 'ada@acme.test', name: 'Ada' }, { email: 'bob@acme.test', name: 'Bob' }]), 2)
  assert.equal(product.hire(ACME, [{ email: 'ADA@acme.test', name: 'Ada' }]), 0)
  await product.add(ACME, 'Bob@acme.test', '')
  await login(product)
  assert.deepEqual(product.stateOf(ACME).accounts.map((it) => [it.login, it.subject, it.source]), [
    ['ada@acme.test', 'subject-ada', 'Product'],
    ['bob@acme.test', 'subject-bob', 'Product'],
  ])
  assert.deepEqual(product.counts(), [[ACME, 2]])
})

test('somebody the IdP does not know is let go without a call to it', async () => {
  const product = played()
  product.hire(ACME, [{ email: 'ada@acme.test', name: 'Ada' }])
  await product.remove(ACME, product.accountsOf(ACME)[0].id)
  assert.deepEqual(product.accountsOf(ACME), [])
  assert.deepEqual(product.calls, [])
})

test('a product that knows no PATCH says so, and takes the whole account instead', async () => {
  const product = played({ settings: () => ({ patch: false, delayMs: 0 }) })
  assert.equal((await product.scim('GET', '/ServiceProviderConfig')).body.patch.supported, false)
  const { body } = await product.scim('POST', '/Users', ada)
  assert.equal((await product.scim('PATCH', `/Users/${body.id}`, { Operations: [] })).status, 501)
  assert.equal((await product.scim('PUT', `/Users/${body.id}`, { ...ada, active: false })).status, 200)
  assert.equal(product.accountsOf(ACME)[0].active, false)
})

test('what a product kept comes back after a restart, sessions do not, and a reset empties it', async () => {
  let changes = 0
  const before = played({ changed: () => changes++ })
  await before.scim('POST', '/Users', ada)
  before.setFault(ACME, 'busy')
  const { session } = await login(before)
  assert.ok(changes >= 3)

  const after = played({ tenants: JSON.parse(JSON.stringify(before.snapshot())) })
  const [was, is] = [before.stateOf(ACME, session), after.stateOf(ACME, session)]
  assert.deepEqual(is, { ...was, signedInAs: undefined, app: undefined })
  await after.scim('GET', '/Users')
  assert.equal(after.stateOf(ACME).events[0].id, was.events[0].id + 1)
  after.reset()
  assert.deepEqual(after.stateOf(ACME).accounts, [])
  assert.deepEqual(after.snapshot(), {})
})

test('everybody the IdP does not know yet is brought at once and noted once, and a refusal ends it', async () => {
  const known = (id, status = 201) => ({ status, body: { subject: `subject-${id}`, status: 'INVITED' } })
  const product = played({ answers: [known('ada'), known('bob', 200), { status: 409, body: { error: 'user_limit_reached' } }, known('cy')] })
  product.hire(ACME, ['ada', 'bob', 'cy'].map((it) => ({ email: `${it}@acme.test`, name: it })))

  const first = product.bring(ACME)
  assert.deepEqual(product.stateOf(ACME).bringing, { done: 0, total: 3 })
  await assert.rejects(product.bring(ACME), /on their way/)
  await assert.rejects(first, /answered 409 user_limit_reached/)
  const state = product.stateOf(ACME)
  assert.equal(state.bringing, undefined)
  assert.deepEqual(state.accounts.map((it) => it.subject), ['subject-ada', 'subject-bob', undefined])
  assert.deepEqual(state.events.slice(0, 2).map((it) => [it.title, it.says]), [
    ['Brought 2 into the IdP', '1 are new there, 1 it knew already'],
    ['Stopped after 2 of 3: The plan of this tenant holds no more users. The IdP answered 409 user_limit_reached', undefined],
  ])

  await product.bring(ACME)
  assert.equal(product.stateOf(ACME).accounts[2].subject, 'subject-cy')
  await assert.rejects(product.bring(ACME), /knows everybody/)
})

test('adding says whether the IdP knew the person, as a second product finds out', async () => {
  const product = played({ answers: [{ status: 201, body: { subject: 's1' } }, { status: 200, body: { subject: 's2' } }] })
  await product.add(ACME, 'ada@acme.test', 'Ada')
  await product.add(ACME, 'bob@acme.test', 'Bob')
  const [bob, ada] = product.stateOf(ACME).events
  assert.match(ada.says, /created the user and mails/)
  assert.match(bob.says, /knew this person already/)
})

test('only who is signed in uses the product, and an erased person leaves nothing behind', async () => {
  const product = played({ settings: () => ({ kind: 'expenses', patch: true, delayMs: 0 }) })
  assert.throws(() => product.use(ACME, 'nobody', { amount: '5', text: 'Tea' }), /Sign in first/)
  const { session } = await login(product)
  product.use(ACME, session, { amount: '12.50', text: 'Taxi' })
  assert.throws(() => product.use(ACME, session, { amount: '-1', text: 'Taxi' }), /The amount is a number/)
  assert.throws(() => product.use(GLOBEX, session, { amount: '1', text: 'Tea' }), /Sign in first/)
  const { app } = product.stateOf(ACME, session)
  assert.equal(app.totalCents, 1250)
  assert.deepEqual(app.entries.map((it) => [it.text, it.cents, it.by]), [['Taxi', 1250, 'ada@acme.test']])

  const [{ id }] = product.accountsOf(ACME)
  await product.scim('PATCH', `/Users/${id}`, { Operations: [{ op: 'replace', path: 'active', value: false }] })
  assert.throws(() => product.use(ACME, session, { amount: '1', text: 'Tea' }), /Sign in first/)
  assert.equal(product.snapshot()[ACME].entries.length, 1)
  await product.scim('DELETE', `/Users/${id}`)
  assert.equal(product.snapshot()[ACME].entries.length, 0)
})

test('a refusal of the IdP reaches the page and keeps nobody', async () => {
  const product = played({ answers: [{ status: 403, body: { error: 'product_not_enabled' } }, { status: 409 }] })
  await assert.rejects(product.add(GLOBEX, 'ada@globex.test', 'Ada'), /An operator gives it in ops.* answered 403 product_not_enabled$/)
  assert.match(product.stateOf(GLOBEX).events[0].says, /does not hold the product/)
  await assert.rejects(product.add(GLOBEX, 'ada@globex.test', 'Ada'), /^Refused: The IdP answered 409$|^Error: The IdP answered 409$/)
  assert.deepEqual(product.accountsOf(GLOBEX), [])
  await assert.rejects(product.remove(GLOBEX, 'nobody'), /no such account/)
})

test('an account the IdP no longer knows goes away here too', async () => {
  const product = played({ answers: [{ status: 404 }] })
  const { body } = await product.scim('POST', '/Users', ada)
  await product.remove(ACME, body.id)
  assert.deepEqual(product.accountsOf(ACME), [])
})

test('a first login makes the account, and the session ends with the access', async () => {
  const product = played()
  const { origin, session } = await login(product)
  assert.equal(origin, ACME)
  assert.equal(product.stateOf(ACME, session).signedInAs, 'ada@acme.test')
  assert.equal(product.stateOf(GLOBEX, session).signedInAs, undefined)
  assert.equal(product.stateOf(ACME).accounts[0].source, 'First login')

  const [{ id }] = product.accountsOf(ACME)
  await product.scim('PATCH', `/Users/${id}`, { Operations: [{ op: 'replace', path: 'active', value: false }] })
  assert.equal(product.stateOf(ACME, session).signedInAs, undefined)
  assert.equal(product.stateOf(ACME).events[0].title, 'Session ended')
  await product.scim('PATCH', `/Users/${id}`, { Operations: [{ op: 'replace', path: 'active', value: true }] })
  assert.equal(product.stateOf(ACME, session).signedInAs, undefined)
})

test('a login belongs to the browser that began it, works once and ends after ten minutes', async () => {
  const product = played()
  const begun = async () => {
    const { location, browser } = await product.startLogin(ACME)
    return { response: good, state: new URL(location).searchParams.get('state'), browser }
  }
  await assert.rejects(product.finishLogin({ ...(await begun()), browser: 'another' }), /not known/)
  const once = await begun()
  await product.finishLogin(once)
  await assert.rejects(product.finishLogin(once), /not known/)
  const late = await begun()
  product.time.now += 11 * 60 * 1000
  await assert.rejects(product.finishLogin(late), /not known/)
  await assert.rejects(product.startLogin(GLOBEX), /no tenant/)
})

test('a response that does not verify opens no session, and the page says why', async () => {
  const product = played()
  assert.deepEqual(await login(product, 'bad'), { origin: ACME })
  assert.equal(product.stateOf(ACME).events[0].title, 'Login refused: The signature does not verify')
  assert.deepEqual(product.accountsOf(ACME), [])
})

test('a token of the product holds what docs/product-api.md asks for', () => {
  const key = keyOf('a phrase')
  const token = tokenFor(key, 'the-product', ACME, 1_800_000_000_500)
  const [header, claims, signature] = token.split('.')
  assert.deepEqual(JSON.parse(Buffer.from(header, 'base64url')), { alg: 'ES256', kid: key.kid })
  assert.deepEqual(JSON.parse(Buffer.from(claims, 'base64url')), { iss: 'the-product', aud: ACME, iat: 1_800_000_000, exp: 1_800_000_060 })
  const signed = { key: createPublicKey(key.key), dsaEncoding: 'ieee-p1363' }
  assert.ok(verify('sha256', Buffer.from(`${header}.${claims}`), signed, Buffer.from(signature, 'base64url')))
})

function served(options) {
  const product = played(options)
  const page = pages({ product, about: () => ({ name: 'Expenses', accent: '#123456' }), origin: ORIGIN, domain: 'idp.test' })
  const ask = (method, path, { headers = {}, body = '' } = {}) => page({ method, url: new URL(path, ORIGIN), headers, body })
  const post = (path, body, origin = ORIGIN) => ask('POST', path, { headers: { origin }, body: JSON.stringify(body) })
  return { product, ask, post }
}

test('the page changes things only for itself, and names a tenant by its subdomain', async () => {
  const { product, ask, post } = served()
  assert.equal((await post('/fault', { tenant: 'acme', fault: 'error' }, 'https://evil.example')).status, 403)
  assert.equal((await ask('POST', '/fault', { body: '{}' })).status, 403)
  assert.equal(product.stateOf(ACME).fault, 'none')
  assert.equal((await post('/fault', { tenant: 'acme', fault: 'error' })).status, 200)
  assert.equal(product.stateOf(ACME).fault, 'error')
  for (const tenant of ['evil.example/', 'a.b', '', undefined]) {
    assert.equal((await post('/fault', { tenant, fault: 'none' })).status, 400, tenant)
  }
  assert.equal((await ask('POST', '/fault', { headers: { origin: ORIGIN }, body: '{' })).status, 400)
  assert.equal((await ask('GET', '/state')).status, 400)
  assert.equal((await ask('GET', '/constructor')).status, 404)
  assert.equal((await post('/constructor', {})).status, 404)
})

test('a login leaves by a redirect and comes back with a session cookie', async () => {
  const { ask } = served()
  const away = await ask('GET', '/login?tenant=acme')
  assert.equal(away.status, 303)
  const location = new URL(away.headers.Location)
  assert.equal(location.origin, ACME)
  assert.match(location.searchParams.get('request'), / false$/)
  const [begun] = away.headers['Set-Cookie']
  assert.match(begun, /^__Host-product-login=\S+; Path=\/; Secure; HttpOnly; SameSite=None$/)

  const form = new URLSearchParams({ SAMLResponse: good, RelayState: location.searchParams.get('state') })
  const back = await ask('POST', '/acs', { headers: { cookie: begun.split(';')[0], origin: ACME }, body: `${form}` })
  assert.equal(back.headers.Location, '/?tenant=acme')
  const [gone, session] = back.headers['Set-Cookie']
  assert.match(gone, /^__Host-product-login=; .*Max-Age=0$/)
  const state = JSON.parse((await ask('GET', '/state?tenant=acme', { headers: { cookie: session.split(';')[0] } })).content)
  assert.equal(state.signedInAs, 'ada@acme.test')
  assert.deepEqual(state.tenants, ['acme'])
  assert.deepEqual(state.product, { name: 'Expenses', accent: '#123456' })
  assert.equal(state.console, `${ACME}/console/admin/service-providers`)

  assert.equal((await ask('POST', '/acs', { body: `${form}` })).status, 400)
  assert.equal((await ask('GET', '/login?tenant=nobody')).status, 400)
})

test('the page comes with a policy that runs only its own files', async () => {
  const { ask } = served()
  const { status, headers, content } = await ask('GET', '/')
  assert.equal(status, 200)
  assert.match(headers['Content-Security-Policy'], /^default-src 'none'; script-src 'self'; style-src 'self';/)
  const page = content.toString('utf8')
  for (const inline of [' style=', '<script>', '<style>']) assert.ok(!page.includes(inline), inline)
})
