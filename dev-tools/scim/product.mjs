// One of our products as the IdP sees it: it takes accounts over SCIM, brings users through the product API and logs them in with SAML.
// Everything is kept by tenant, and every step is noted, so its page can show what happened.
import { randomBytes } from 'node:crypto'
import { create, failure, serve } from './accounts.mjs'
import { enter, Mistake, viewOf } from './apps.mjs'

const MAX_EVENTS = 200
const LOGIN_LIVES_MS = 10 * 60 * 1000
const MAX_LOGINS = 1000
const MAIL = 'urn:oid:0.9.2342.19200300.100.1.3'
const NAME = 'urn:oid:2.16.840.1.113730.3.1.241'

/** What the page can make the product do with the calls of the IdP for one tenant. `null` never answers. */
export const FAULTS = {
  none: undefined,
  error: failure(500, 'The page asked for this answer'),
  token: failure(401, 'The page asked for this answer'),
  busy: { ...failure(429, 'The page asked for this answer'), headers: { 'Retry-After': '60' } },
  silent: { status: null },
}

/** What a refusal of the product API means to a person at the page, see "Other answers" in docs/product-api.md. */
const REFUSALS = {
  '403 product_not_enabled':
    'This tenant does not hold the product, or operators suspended it. An operator gives it in ops: Tenants, the tenant, Request other entitlements',
  '409 user_limit_reached': 'The plan of this tenant holds no more users',
  403: 'Operators suspended this tenant',
  404: 'No tenant lives at this address',
  503: 'The tenant got the product a moment ago. Try again in 30 seconds',
}

/** What a person at the page did wrong, or what the IdP refused, in words for that person. */
export class Refused extends Error {}

const secret = () => randomBytes(32).toString('base64url')

/**
 * `sp` holds the entity ID and the ACS, `tenantOf` checks the token of a SCIM call, `idp` calls the IdP, `token` signs for the product
 * API and `saml` gives infra/deploy/saml.mjs, whose packages only a login needs. `settings` tells how it behaves now, `tenants` is what
 * [snapshot] gave before a restart, and `changed` hears of everything worth keeping. Sessions and logins under way are not kept.
 */
export function product({ sp, tenantOf, idp, token, saml, settings = () => ({ kind: 'notes', patch: true, delayMs: 0 }), tenants: kept = {}, changed = () => {}, now = Date.now }) {
  const tenants = new Map(
    Object.entries(kept).map(([origin, it]) => [origin, { entries: [], ...it, accounts: new Map(it.accounts), sources: new Map(it.sources) }]),
  )
  const sessions = new Map()
  const logins = new Map()
  /** The people under way into the IdP, by tenant. Not kept: after a restart somebody asks again. */
  const bringing = new Map()
  let events = Math.max(0, ...[...tenants.values()].flatMap((it) => it.events.map((event) => event.id)))

  function at(origin) {
    if (!tenants.has(origin)) tenants.set(origin, { accounts: new Map(), sources: new Map(), entries: [], events: [], fault: 'none' })
    return tenants.get(origin)
  }

  const snapshot = () =>
    Object.fromEntries([...tenants].map(([origin, it]) => [origin, { ...it, accounts: [...it.accounts], sources: [...it.sources] }]))

  function note(origin, event) {
    const { events: noted } = at(origin)
    noted.unshift({ id: ++events, at: new Date(now()).toISOString(), ...event })
    noted.length = Math.min(noted.length, MAX_EVENTS)
    changed()
  }

  const bySubject = (origin, subject) => [...at(origin).accounts.values()].find((it) => it.externalId === subject)

  /** Whoever lost the access is out at once, as docs/product-scim.md asks of a product. */
  function endSessions(origin) {
    for (const [id, session] of sessions) {
      if (session.tenant !== origin || bySubject(origin, session.subject)?.active === true) continue
      sessions.delete(id)
      note(origin, { kind: 'session', title: 'Session ended', who: session.login })
    }
  }

  function titleOf(method, path, body) {
    if (path === '/ServiceProviderConfig') return 'Asked what the product supports'
    if (method === 'GET') return 'Looked for accounts'
    if (method === 'POST') return 'Create an account'
    if (method === 'DELETE') return 'Erase an account'
    const active = method === 'PUT' ? body.active : body.Operations?.find((it) => it.path === 'active')?.value
    if (active === undefined || method === 'PUT') return 'Change an account'
    return active ? 'Give the access back' : 'Take the access away'
  }

  async function scim({ method, path, filter, body, authorization }) {
    const origin = await tenantOf(authorization)
    if (origin === null) return failure(401, 'The token is not valid')
    const tenant = at(origin)
    const id = path.split('/')[2]
    const before = tenant.accounts.get(id)?.userName
    const { patch, delayMs } = settings()
    if (delayMs > 0) await new Promise((resolve) => setTimeout(resolve, delayMs))
    const answer = FAULTS[tenant.fault] ?? serve(tenant.accounts, { method, path, filter, body, patch })
    if (method === 'POST' && answer.status === 201) tenant.sources.set(answer.body.id, 'SCIM')
    if (method === 'DELETE' && answer.status === 204) forget(tenant, id)
    note(origin, {
      kind: 'scim',
      title: titleOf(method, path, body),
      who: tenant.accounts.get(id)?.userName ?? before ?? body.userName,
      call: `${method} ${path}${filter === null ? '' : `?filter=${filter}`}`,
      status: answer.status,
      body: method === 'GET' || method === 'DELETE' ? undefined : body,
    })
    endSessions(origin)
    return answer
  }

  /** An erased person leaves nothing behind, as docs/product-scim.md asks. */
  function forget(tenant, id) {
    tenant.sources.delete(id)
    tenant.entries = tenant.entries.filter((it) => it.who !== id)
  }

  async function callApi(origin, method, path, body) {
    const answer = await idp(origin, `/api/product${path}`, { method, body, headers: { Authorization: `Bearer ${await token(origin)}` } })
    let error
    try {
      error = JSON.parse(answer.text).error
    } catch {
      // Many answers have no body.
    }
    return { ...answer, error }
  }

  const codeOf = ({ status, error }) => [status, error].filter(Boolean).join(' ')
  const refusal = (answer) => {
    const code = codeOf(answer)
    return new Refused(Object.hasOwn(REFUSALS, code) ? `${REFUSALS[code]}. The IdP answered ${code}` : `The IdP answered ${code}`)
  }

  /**
   * The account of whom the IdP named: known by the subject, and by the login for somebody the product had before it met the IdP, who
   * gets the subject then.
   */
  function keep(origin, { subject, login, name }, source) {
    const { accounts, sources } = at(origin)
    const same = (it) => it.externalId === undefined && it.userName.toLowerCase() === login.toLowerCase()
    const known = bySubject(origin, subject) ?? [...accounts.values()].find(same)
    if (known !== undefined) {
      accounts.set(known.id, { ...known, externalId: subject, active: true })
      return
    }
    const { status, body } = create(accounts, { externalId: subject, userName: login, ...(name ? { displayName: name } : {}), active: true })
    if (status !== 201) throw new Refused(`${login} belongs to another account here`)
    sources.set(body.id, source)
  }

  const OUTCOMES = {
    200: 'The IdP knew this person already: no second account and no second mail',
    201: 'The IdP created the user and mails an invitation',
  }
  const WITHOUT_EMAIL = 'The IdP created the user. An admin of the company hands them a QR code'

  const isEmail = (login) => login.includes('@')
  const named = (login) => (isEmail(login) ? { email: login } : { username: login })

  /** [login] is an email or a username, as the person signs in to the IdP with. */
  async function add(origin, login, name) {
    const body = name === '' ? named(login) : { ...named(login), name }
    const answer = await callApi(origin, 'PUT', '/users', body)
    const says = answer.status === 201 && !isEmail(login) ? WITHOUT_EMAIL : (OUTCOMES[answer.status] ?? REFUSALS[codeOf(answer)])
    note(origin, { kind: 'api', title: 'Bring a user', who: login, call: 'PUT /api/product/users', status: answer.status, says, body })
    if (!Object.hasOwn(OUTCOMES, answer.status)) throw refusal(answer)
    keep(origin, { subject: JSON.parse(answer.text).subject, login, name }, 'Product API')
  }

  const strangers = (origin) => [...at(origin).accounts.values()].filter((it) => it.externalId === undefined)

  /**
   * Everybody whom the IdP does not know from here yet, one after another, and noted once: two hundred calls would bury the rest. The
   * first refusal ends it, since the next would get the same, such as at the user limit.
   */
  async function bring(origin) {
    if (bringing.has(origin)) throw new Refused('They are on their way already')
    const people = strangers(origin)
    if (people.length === 0) throw new Refused('The IdP knows everybody already')
    const progress = { done: 0, total: people.length }
    bringing.set(origin, progress)
    const count = { 200: 0, 201: 0 }
    try {
      for (const { userName: login, displayName: name } of people) {
        const answer = await callApi(origin, 'PUT', '/users', { ...named(login), name })
        if (!Object.hasOwn(OUTCOMES, answer.status)) throw refusal(answer)
        keep(origin, { subject: JSON.parse(answer.text).subject, login, name }, 'Product API')
        count[answer.status]++
        progress.done++
      }
    } catch (error) {
      note(origin, { kind: 'api', title: `Stopped after ${progress.done} of ${progress.total}: ${error.message}` })
      throw error
    } finally {
      bringing.delete(origin)
      if (progress.done > 0) note(origin, { kind: 'api', title: `Brought ${progress.done} into the IdP`, says: `${count[201]} are new there, ${count[200]} it knew already` })
    }
  }

  /** Somebody signed in does what the product is for. */
  function use(origin, session, input) {
    const who = signedIn(origin, session)
    if (who === undefined) throw new Refused('Sign in first')
    try {
      enter(settings().kind, at(origin).entries, who.id, input, new Date(now()).toISOString())
    } catch (error) {
      throw error instanceof Mistake ? new Refused(error.message) : error
    }
    changed()
  }

  function signedIn(origin, session) {
    const known = sessions.get(session)
    return known?.tenant === origin ? bySubject(origin, known.subject) : undefined
  }

  /** Users of the product alone, as before it was connected to the IdP. Those it has already stay as they are. */
  function hire(origin, people) {
    const { accounts, sources } = at(origin)
    let hired = 0
    for (const { email, name } of people) {
      const { status, body } = create(accounts, { userName: email, displayName: name, active: true })
      if (status !== 201) continue
      sources.set(body.id, 'Product')
      hired++
    }
    note(origin, { kind: 'local', title: `Hired ${hired}` })
    return hired
  }

  async function remove(origin, id) {
    const { accounts } = at(origin)
    const account = accounts.get(id)
    if (account === undefined) throw new Refused('There is no such account')
    if (account.externalId === undefined) {
      accounts.delete(id)
      forget(at(origin), id)
      note(origin, { kind: 'local', title: 'Removed', who: account.userName })
      return
    }
    const answer = await callApi(origin, 'DELETE', `/users/${encodeURIComponent(account.externalId)}`)
    note(origin, { kind: 'api', title: 'Let a user go', who: account.userName, call: 'DELETE /api/product/users/{subject}', status: answer.status })
    // 404: the IdP was reset, or erased the user, so the product keeps an account nobody owns.
    if (answer.status === 404) {
      accounts.delete(id)
      forget(at(origin), id)
    } else if (answer.status !== 204) throw refusal(answer)
    else if (accounts.has(id)) accounts.set(id, { ...accounts.get(id), active: false })
    endSessions(origin)
  }

  async function identityProvider(origin) {
    const { identityProviderOf } = await saml()
    const metadata = await idp(origin, '/saml/metadata')
    if (metadata.status !== 200) throw new Refused(`${origin} is no tenant of the IdP`)
    return identityProviderOf(metadata.text)
  }

  /** The browser gets a secret of its own, so nobody can finish a login in the browser of somebody else. */
  async function startLogin(origin) {
    const { authnRequest, redirectUrl } = await saml()
    const { sso } = await identityProvider(origin)
    for (const [state, login] of logins) if (login.until < now()) logins.delete(state)
    if (logins.size >= MAX_LOGINS) throw new Refused('Too many logins are under way')
    const [state, browser, requestId] = [secret(), secret(), `_${secret()}`]
    logins.set(state, { origin, browser, requestId, until: now() + LOGIN_LIVES_MS })
    const request = authnRequest({ id: requestId, issueInstant: new Date(now()), destination: sso, sp, forceAuthn: false })
    return { location: redirectUrl(sso, request, state), browser }
  }

  async function finishLogin({ response, state, browser }) {
    const begun = logins.get(state)
    logins.delete(state)
    if (begun === undefined || begun.browser !== browser || begun.until < now()) throw new Refused('This login is not known here. Start again.')
    const { origin, requestId } = begun
    try {
      const { verifyResponse } = await saml()
      const xml = Buffer.from(response ?? '', 'base64').toString('utf8')
      const { nameId, attributes } = verifyResponse(xml, { idp: await identityProvider(origin), sp, requestId, now: now() })
      const known = bySubject(origin, nameId)
      const login = known?.userName ?? attributes[MAIL] ?? nameId
      keep(origin, { subject: nameId, login, name: attributes[NAME] }, 'First login')
      const session = secret()
      sessions.set(session, { tenant: origin, subject: nameId, login })
      note(origin, { kind: 'login', title: known === undefined ? 'First login' : 'Login', who: login })
      return { origin, session }
    } catch (error) {
      note(origin, { kind: 'login', title: `Login refused: ${error.message}` })
      return { origin }
    }
  }

  function logout(session) {
    const known = sessions.get(session)
    if (known === undefined) return
    sessions.delete(session)
    note(known.tenant, { kind: 'login', title: 'Logout', who: known.login })
  }

  function setFault(origin, fault) {
    if (!Object.hasOwn(FAULTS, fault)) throw new Refused('No such fault')
    at(origin).fault = fault
    changed()
  }

  function stateOf(origin, session) {
    const { accounts, sources, entries, events: noted, fault } = tenants.get(origin) ?? { accounts: new Map(), sources: new Map(), entries: [], events: [], fault: 'none' }
    const who = signedIn(origin, session)
    const app = who && viewOf(settings().kind, entries, who.id)
    return {
      tenants: [...tenants].filter(([, it]) => it.accounts.size > 0).map(([it]) => it),
      signedInAs: who?.userName,
      app: app && { ...app, entries: app.entries.map(({ who: id, ...it }) => ({ ...it, by: accounts.get(id)?.displayName ?? accounts.get(id)?.userName })) },
      bringing: bringing.get(origin),
      accounts: [...accounts.values()].map((it) => ({
        id: it.id,
        login: it.userName,
        name: it.displayName,
        subject: it.externalId,
        active: it.active === true,
        source: sources.get(it.id),
      })),
      events: noted,
      fault,
    }
  }

  const counts = () => [...tenants].map(([origin, it]) => [origin, it.accounts.size]).filter(([, count]) => count > 0)

  function reset() {
    tenants.clear()
    sessions.clear()
    logins.clear()
    changed()
  }

  const accountsOf = (origin) => [...(tenants.get(origin)?.accounts.values() ?? [])]

  return { scim, add, bring, use, hire, remove, reset, snapshot, counts, startLogin, finishLogin, logout, setFault, stateOf, accountsOf }
}
