// Services of the local environment that take accounts over SCIM 2.0 from `worker`, see dev-tools/README.md: an app of a customer at
// /scim/v2, for one token, and our products at /<product>/scim/v2, for what the IdP signs. At a host of its own each product shows what it
// got, brings users and logs them in. dev-tools/product.sh adds products.
import { createServer } from 'node:http'
import { failure, serve } from './accounts.mjs'
import { idpAt } from './idp.mjs'
import { Refused } from './product.mjs'
import { products } from './products.mjs'

const TOKEN = process.env.SCIM_TOKEN ?? 'local-scim-token'
const DOMAIN = process.env.IDP_DOMAIN ?? 'idp.test'
const APP_BASE = '/scim/v2'
const MAX_BODY = 1024 * 1024
const SILENCE_MS = 60_000

class TooLarge extends Error {}

const tenant = new RegExp(`^https://[a-z0-9-]+\\.${DOMAIN.replaceAll('.', '\\.')}$`)
const catalog = products({
  folder: process.env.PRODUCTS_DIR ?? '/products',
  domain: DOMAIN,
  idp: idpAt(process.env.APP_ADDRESS ?? 'http://app:8080'),
  saml: () => import('../../infra/deploy/saml.mjs'),
  serves: (origin) => tenant.test(origin),
})
const ofApp = new Map()

/** What dev-tools/product.sh and the e2e tests ask, inside the compose network alone. */
function local({ method, url, body }) {
  const [, , , host, what] = url.pathname.split('/')
  if (host === undefined) return { status: 200, body: catalog.all().map((it) => it.describe()) }
  const product = catalog.at(host)
  if (product === undefined) return failure(404, `No product answers at ${host}`)
  if (what === 'accounts') return { status: 200, body: product.accountsOf(url.searchParams.get('tenant')) }
  if (method === 'GET') return { status: 200, body: product.describe() }
  if (method === 'DELETE') {
    product.reset()
    return { status: 200, body: product.describe() }
  }
  const { settings, tenants = [], users = 0 } = JSON.parse(body)
  if (settings !== undefined) product.configure(settings)
  if (users > 0) for (const name of tenants) product.fill(name, users)
  return { status: 200, body: product.describe() }
}

async function scim({ method, url, headers, body }) {
  const { authorization } = headers
  const trusted = authorization === `Bearer ${TOKEN}`
  if (url.pathname === '/health') return { status: 204 }
  if (url.pathname === '/local/routes') return { status: 200, headers: { 'Content-Type': 'application/json' }, body: catalog.routes() }
  if (/^\/local\/products(\/|$)/.test(url.pathname)) return trusted ? local({ method, url, body }) : failure(401, 'The token is not valid')
  const [, host, path] = /^(?:\/([a-z0-9-]+))?\/scim\/v2(\/.*)$/.exec(url.pathname) ?? []
  const product = host === undefined ? undefined : catalog.at(host)
  if (path === undefined || (host !== undefined && product === undefined)) return failure(404, 'Nothing here')
  const call = { method, path, filter: url.searchParams.get('filter'), body: body === '' ? {} : JSON.parse(body) }
  if (product !== undefined) return product.scim({ ...call, authorization })
  return trusted ? serve(ofApp, call) : failure(401, 'The token is not valid')
}

async function answer(request, body) {
  const url = new URL(request.url, 'http://scim')
  const asked = { method: request.method, url, headers: request.headers, body }
  const [host, ...rest] = (request.headers.host ?? '').split('.')
  if (rest.join('.') === DOMAIN) return catalog.at(host)?.page(asked) ?? { status: 404, headers: { 'Content-Type': 'text/plain' }, content: 'No such product' }
  const { status, headers, body: content } = await scim(asked)
  return { status, headers: { 'Content-Type': 'application/scim+json', ...headers }, content: content === undefined ? undefined : JSON.stringify(content) }
}

async function read(request) {
  let content = ''
  for await (const chunk of request) {
    content += chunk
    if (content.length > MAX_BODY) throw new TooLarge()
  }
  return content
}

function failed(error) {
  const [status, detail] =
    error instanceof TooLarge
      ? [413, 'The request is too large']
      : error instanceof Refused
        ? [400, error.message]
        : error instanceof SyntaxError || error instanceof URIError
          ? [400, 'The request is malformed']
          : [500, 'Something went wrong']
  if (status === 500) console.error(error)
  return { status, headers: { 'Content-Type': 'application/scim+json' }, content: JSON.stringify(failure(status, detail).body) }
}

const server = createServer(async (request, response) => {
  let result
  try {
    result = await answer(request, await read(request))
  } catch (error) {
    result = failed(error)
  }
  if (result.status === null) return setTimeout(() => response.destroy(), SILENCE_MS).unref()
  response.writeHead(result.status, result.headers)
  response.end(result.content)
}).listen(8080)

process.on('SIGTERM', () => {
  catalog.flush()
  server.closeAllConnections()
  server.close(() => process.exit(0))
})
