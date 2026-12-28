// Services that take accounts over SCIM 2.0, users alone and in memory, for `worker` of the local environment, see dev-tools/README.md:
// an app of a customer at /scim/v2, for one token, and the product Handbook at /handbook/scim/v2, for what the IdP signs.
import { randomUUID } from 'node:crypto'
import { createServer, request as call } from 'node:http'
import { tokenCheck } from './token.mjs'

const TOKEN = process.env.SCIM_TOKEN ?? 'local-scim-token'
const DOMAIN = process.env.IDP_DOMAIN ?? 'idp.test'
const APP = process.env.APP_ADDRESS ?? 'http://app:8080'
const APP_BASE = '/scim/v2'
const PRODUCT_BASE = '/handbook/scim/v2'
const FILTER = /^(userName|externalId) eq "((?:[^"\\]|\\.)*)"$/

const failure = (status, detail) => ({ status, body: { schemas: ['urn:ietf:params:scim:api:messages:2.0:Error'], status: `${status}`, detail } })
const same = (a, b) => a.toLowerCase() === b.toLowerCase()

/** The container knows neither the name of the tenant nor the certificate of its address, so it asks `app` itself and names the host. */
function keysOf(origin) {
  return new Promise((resolve, reject) => {
    const asked = call(`${APP}/api/product/keys`, { headers: { Host: new URL(origin).host }, timeout: 5000 }, async (answer) => {
      let content = ''
      for await (const chunk of answer) content += chunk
      if (answer.statusCode === 200) resolve(JSON.parse(content))
      else reject(new Error(`The IdP answered ${answer.statusCode}`))
    })
    asked.on('timeout', () => asked.destroy(new Error('The IdP does not answer')))
    asked.on('error', reject)
    asked.end()
  })
}

const tenant = new RegExp(`^https://[a-z0-9-]+\\.${DOMAIN.replaceAll('.', '\\.')}$`)
const tenantOf = tokenCheck({ audience: `http://scim:8080${PRODUCT_BASE}`, serves: (origin) => tenant.test(origin), keysOf })

/** The accounts of the app, and those of the product by the tenant they belong to. */
const ofApp = new Map()
const ofProduct = new Map()

function list(accounts, filter) {
  const all = [...accounts.values()]
  const wanted = filter === null ? null : FILTER.exec(filter)
  if (filter !== null && wanted === null) return failure(400, 'Only userName eq and externalId eq are known')
  const value = wanted?.[2].replace(/\\(.)/g, '$1')
  const found =
    wanted === null ? all : all.filter((it) => (wanted[1] === 'userName' ? same(it.userName, value) : it.externalId === value))
  return { status: 200, body: { schemas: ['urn:ietf:params:scim:api:messages:2.0:ListResponse'], totalResults: found.length, Resources: found } }
}

function create(accounts, account) {
  if (typeof account.userName !== 'string') return failure(400, 'A user needs a userName')
  const taken = [...accounts.values()].some(
    (it) => same(it.userName, account.userName) || (it.externalId !== undefined && it.externalId === account.externalId),
  )
  if (taken) return failure(409, 'The userName or the externalId is taken')
  const created = { ...account, id: randomUUID() }
  accounts.set(created.id, created)
  return { status: 201, body: created }
}

function change(accounts, id, method, body) {
  const account = accounts.get(id)
  if (account === undefined) return failure(404, 'No such user')
  switch (method) {
    case 'GET':
      return { status: 200, body: account }
    case 'PUT':
      accounts.set(id, { ...body, id })
      return { status: 200, body: accounts.get(id) }
    case 'PATCH':
      for (const { path, value } of body.Operations) account[path] = value
      return { status: 200, body: account }
    case 'DELETE':
      accounts.delete(id)
      return { status: 204 }
    default:
      return failure(405, 'Not known')
  }
}

function serve(accounts, request, url, base, body) {
  const [resource, id] = url.pathname.slice(base.length + 1).split('/').map(decodeURIComponent)
  if (resource === 'ServiceProviderConfig') return { status: 200, body: { patch: { supported: true }, filter: { supported: true, maxResults: 200 } } }
  if (resource !== 'Users') return failure(404, 'Only users are kept')
  if (id !== undefined) return change(accounts, id, request.method, body)
  return request.method === 'POST' ? create(accounts, body) : list(accounts, url.searchParams.get('filter'))
}

async function answer(request, url, body) {
  const { authorization } = request.headers
  const local = authorization === `Bearer ${TOKEN}`
  if (url.pathname === '/health') return { status: 204 }
  // For whoever looks at the environment: what the product keeps for one tenant.
  if (url.pathname === '/handbook/accounts' && local) return { status: 200, body: [...(ofProduct.get(url.searchParams.get('tenant'))?.values() ?? [])] }
  if (url.pathname.startsWith(`${APP_BASE}/`)) return local ? serve(ofApp, request, url, APP_BASE, body) : failure(401, 'The token is not valid')
  if (!url.pathname.startsWith(`${PRODUCT_BASE}/`)) return failure(404, 'Nothing here')
  const origin = await tenantOf(authorization)
  if (origin === null) return failure(401, 'The token is not valid')
  if (!ofProduct.has(origin)) ofProduct.set(origin, new Map())
  return serve(ofProduct.get(origin), request, url, PRODUCT_BASE, body)
}

createServer(async (request, response) => {
  let result
  try {
    let content = ''
    for await (const chunk of request) content += chunk
    result = await answer(request, new URL(request.url, 'http://scim'), content === '' ? {} : JSON.parse(content))
  } catch (error) {
    result = error instanceof SyntaxError || error instanceof URIError ? failure(400, 'The request is malformed') : failure(500, 'Something went wrong')
  }
  response.writeHead(result.status, { 'Content-Type': 'application/scim+json' })
  response.end(result.body === undefined ? undefined : JSON.stringify(result.body))
}).listen(8080)
