// The pages of a local product and what their buttons call, at the host of the product.
import { readFileSync } from 'node:fs'
import { Refused } from './product.mjs'

const SESSION = '__Host-product-session'
const LOGIN = '__Host-product-login'
const HEADERS = {
  'Content-Security-Policy':
    "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'",
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'no-referrer',
  'Cache-Control': 'no-store',
}
const FILES = Object.fromEntries(
  [
    ['/', 'index.html', 'text/html; charset=utf-8'],
    ['/page.js', 'page.js', 'text/javascript; charset=utf-8'],
    ['/page.css', 'page.css', 'text/css; charset=utf-8'],
  ].map(([path, file, type]) => [path, { type, content: readFileSync(new URL(`./pages/${file}`, import.meta.url), 'utf8') }]),
)

const ESCAPES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }
const escaped = (value) => value.replace(/[&<>"']/g, (it) => ESCAPES[it])

const json = (status, value) => ({ status, type: 'application/json', content: JSON.stringify(value) })
const text = (status, content) => ({ status, type: 'text/plain; charset=utf-8', content })
const redirect = (location, cookies = []) => ({ status: 303, headers: { Location: location, 'Set-Cookie': cookies } })
const cookie = (name, value, sameSite) => `${name}=${value}; Path=/; Secure; HttpOnly; SameSite=${sameSite}`
const gone = (name, sameSite) => `${cookie(name, '', sameSite)}; Max-Age=0`

const cookiesOf = (header = '') => Object.fromEntries(header.split('; ').map((it) => [it.split('=', 1)[0], it.slice(it.indexOf('=') + 1)]))

/**
 * `about` gives the name, the kind and the colour of the product, `domain` is the one of the environment, `origin` the one of the
 * product, and a page names a tenant by its subdomain.
 */
export function pages({ product, about, origin, domain }) {
  function tenantOf(name) {
    if (typeof name !== 'string' || !/^[a-z0-9][a-z0-9-]{0,62}$/.test(name)) throw new Refused('A tenant is named by its subdomain, such as acme')
    return `https://${name}.${domain}`
  }
  const nameOf = (tenant) => new URL(tenant).hostname.split('.', 1)[0]

  const actions = {
    '/users': ({ tenant, email, name }) => product.add(tenantOf(tenant), `${email ?? ''}`.trim(), `${name ?? ''}`.trim()),
    '/users/bring': ({ tenant }) => product.bring(tenantOf(tenant)),
    '/entries': ({ tenant, ...input }, session) => product.use(tenantOf(tenant), session, input),
    '/users/removal': ({ tenant, id }) => product.remove(tenantOf(tenant), id),
    '/fault': ({ tenant, fault }) => product.setFault(tenantOf(tenant), fault),
    '/logout': (_, session) => product.logout(session),
  }

  async function answer(method, url, headers, body) {
    const cookies = cookiesOf(headers.cookie)
    const session = cookies[SESSION]
    if (method === 'GET') {
      if (Object.hasOwn(FILES, url.pathname)) {
        // Filled in here, or every reload would show the page without its name and in another colour first.
        const { name, accent } = about()
        const { type, content } = FILES[url.pathname]
        return { status: 200, type, content: content.replaceAll('{{name}}', () => escaped(name)).replaceAll('{{accent}}', () => accent) }
      }
      if (url.pathname === '/state') {
        const tenant = tenantOf(url.searchParams.get('tenant'))
        const state = product.stateOf(tenant, session)
        return json(200, { ...state, product: about(), tenants: state.tenants.map(nameOf), console: `${tenant}/console/admin/service-providers` })
      }
      if (url.pathname === '/login') {
        const { location, browser } = await product.startLogin(tenantOf(url.searchParams.get('tenant')))
        // The IdP posts the answer from another site, which only a cookie with None comes along with.
        return redirect(location, [cookie(LOGIN, browser, 'None')])
      }
      return text(404, 'Nothing here')
    }
    if (method !== 'POST') return text(405, 'Not known')
    if (url.pathname === '/acs') {
      const form = new URLSearchParams(body)
      const login = await product.finishLogin({ response: form.get('SAMLResponse'), state: form.get('RelayState'), browser: cookies[LOGIN] })
      const kept = login.session === undefined ? [] : [cookie(SESSION, login.session, 'Lax')]
      return redirect(`/?tenant=${nameOf(login.origin)}`, [gone(LOGIN, 'None'), ...kept])
    }
    if (!Object.hasOwn(actions, url.pathname)) return text(404, 'Nothing here')
    // Another site could post here as well, and a browser always names it.
    if (headers.origin !== origin) return text(403, 'Only the page itself may ask this')
    await actions[url.pathname](JSON.parse(body), session)
    return json(200, {})
  }

  return async function handle({ method, url, headers, body }) {
    let result
    try {
      result = await answer(method, url, headers, body)
    } catch (error) {
      if (error instanceof Refused) result = url.pathname === '/login' || url.pathname === '/acs' ? text(400, error.message) : json(400, { error: error.message })
      else if (error instanceof SyntaxError) result = json(400, { error: 'The request is malformed' })
      else throw error
    }
    const { status, type, content, headers: own } = result
    return { status, headers: { ...HEADERS, ...(type ? { 'Content-Type': type } : {}), ...own }, content }
  }
}
