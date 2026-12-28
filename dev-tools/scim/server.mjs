// A service that takes accounts over SCIM 2.0, as an app of a customer would: users alone, in memory, for one token. `worker` of the
// local environment calls it at http://scim:8080/scim/v2, see dev-tools/README.md.
import { randomUUID } from 'node:crypto'
import { createServer } from 'node:http'

const TOKEN = process.env.SCIM_TOKEN ?? 'local-scim-token'
const BASE = '/scim/v2'
const FILTER = /^userName eq "((?:[^"\\]|\\.)*)"$/
const accounts = new Map()

const failure = (status, detail) => ({ status, body: { schemas: ['urn:ietf:params:scim:api:messages:2.0:Error'], status: `${status}`, detail } })
const named = (userName) => [...accounts.values()].filter((it) => it.userName.toLowerCase() === userName.toLowerCase())

function list(filter) {
  const wanted = filter === null ? null : FILTER.exec(filter)
  if (filter !== null && wanted === null) return failure(400, 'Only userName eq is known')
  const found = wanted === null ? [...accounts.values()] : named(wanted[1].replace(/\\(.)/g, '$1'))
  return { status: 200, body: { schemas: ['urn:ietf:params:scim:api:messages:2.0:ListResponse'], totalResults: found.length, Resources: found } }
}

function create(account) {
  if (typeof account.userName !== 'string') return failure(400, 'A user needs a userName')
  if (named(account.userName).length > 0) return failure(409, 'The userName is taken')
  const created = { ...account, id: randomUUID() }
  accounts.set(created.id, created)
  return { status: 201, body: created }
}

function change(id, method, body) {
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

function answer(request, url, body) {
  if (url.pathname === '/health') return { status: 204 }
  if (!url.pathname.startsWith(`${BASE}/`)) return failure(404, 'Nothing here')
  if (request.headers.authorization !== `Bearer ${TOKEN}`) return failure(401, 'The token is not valid')
  const [resource, id] = url.pathname.slice(BASE.length + 1).split('/').map(decodeURIComponent)
  if (resource === 'ServiceProviderConfig') return { status: 200, body: { patch: { supported: true }, filter: { supported: true, maxResults: 200 } } }
  if (resource !== 'Users') return failure(404, 'Only users are kept')
  if (id !== undefined) return change(id, request.method, body)
  return request.method === 'POST' ? create(body) : list(url.searchParams.get('filter'))
}

createServer(async (request, response) => {
  let result
  try {
    let content = ''
    for await (const chunk of request) content += chunk
    result = answer(request, new URL(request.url, 'http://scim'), content === '' ? {} : JSON.parse(content))
  } catch {
    result = failure(400, 'The request is malformed')
  }
  response.writeHead(result.status, { 'Content-Type': 'application/scim+json' })
  response.end(result.body === undefined ? undefined : JSON.stringify(result.body))
}).listen(8080)
