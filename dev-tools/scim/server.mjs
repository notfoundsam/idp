// Services of the local environment that take accounts over SCIM 2.0 from `worker`, see dev-tools/README.md: an app of a customer at
// /scim/v2, for one token, and the product Handbook at /handbook/scim/v2, for what the IdP signs. At a host of its own Handbook shows
// what it got, brings users and logs them in.
import { readFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { failure, serve } from './accounts.mjs'
import { idpAt, keyOf, tokenFor } from './idp.mjs'
import { pages } from './pages.mjs'
import { product } from './product.mjs'
import { tokenCheck } from './token.mjs'

const TOKEN = process.env.SCIM_TOKEN ?? 'local-scim-token'
const DOMAIN = process.env.IDP_DOMAIN ?? 'idp.test'
const PRODUCT_IDS = process.env.PRODUCT_IDS ?? '/products/ids.json'
const APP_BASE = '/scim/v2'
const PRODUCT_BASE = '/handbook/scim/v2'
const HOST = `handbook.${DOMAIN}`
const ORIGIN = `https://${HOST}`
const MAX_BODY = 1024 * 1024
const SILENCE_MS = 60_000

class TooLarge extends Error {}

const idp = idpAt(process.env.APP_ADDRESS ?? 'http://app:8080')

async function keysOf(origin) {
  const answer = await idp(origin, '/api/product/keys')
  if (answer.status !== 200) throw new Error(`The IdP answered ${answer.status}`)
  return JSON.parse(answer.text)
}

const key = keyOf('local key of the product Handbook')

/** The catalog gives a product its ID, which an operator tells the team. Here the service `product-ids` of compose writes it down. */
async function token(origin) {
  const { Handbook: id } = JSON.parse(await readFile(PRODUCT_IDS, 'utf8'))
  return tokenFor(key, id, origin)
}

const tenant = new RegExp(`^https://[a-z0-9-]+\\.${DOMAIN.replaceAll('.', '\\.')}$`)
const handbook = product({
  sp: { entityId: `${ORIGIN}/saml`, acs: `${ORIGIN}/acs` },
  tenantOf: tokenCheck({ audience: `http://scim:8080${PRODUCT_BASE}`, serves: (origin) => tenant.test(origin), keysOf }),
  idp,
  token,
  saml: () => import('../../infra/deploy/saml.mjs'),
})
const page = pages({ product: handbook, origin: ORIGIN, domain: DOMAIN })

const ofApp = new Map()

async function scim({ method, url, headers, body }) {
  const { authorization } = headers
  const local = authorization === `Bearer ${TOKEN}`
  if (url.pathname === '/health') return { status: 204 }
  // For the e2e tests: what the product keeps for one tenant.
  if (url.pathname === '/handbook/accounts' && local) return { status: 200, body: handbook.accountsOf(url.searchParams.get('tenant')) }
  const base = [APP_BASE, PRODUCT_BASE].find((it) => url.pathname.startsWith(`${it}/`))
  if (base === undefined) return failure(404, 'Nothing here')
  const call = { method, path: url.pathname.slice(base.length), filter: url.searchParams.get('filter'), body: body === '' ? {} : JSON.parse(body) }
  if (base === PRODUCT_BASE) return handbook.scim({ ...call, authorization })
  return local ? serve(ofApp, call) : failure(401, 'The token is not valid')
}

async function answer(request, body) {
  const url = new URL(request.url, 'http://scim')
  const asked = { method: request.method, url, headers: request.headers, body }
  if (request.headers.host === HOST) return page(asked)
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
      : error instanceof SyntaxError || error instanceof URIError
        ? [400, 'The request is malformed']
        : [500, 'Something went wrong']
  if (status === 500) console.error(error)
  return { status, headers: { 'Content-Type': 'application/scim+json' }, content: JSON.stringify(failure(status, detail).body) }
}

createServer(async (request, response) => {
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
