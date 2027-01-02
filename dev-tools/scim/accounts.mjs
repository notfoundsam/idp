// The users of a service as SCIM 2.0 keeps them (RFC 7644), in memory: a Map from the ID to the account.
import { randomUUID } from 'node:crypto'

const FILTER = /^(userName|externalId) eq "((?:[^"\\]|\\.)*)"$/
const ATTRIBUTES = ['userName', 'externalId', 'displayName', 'name', 'emails', 'active']

export const failure = (status, detail) => ({
  status,
  body: { schemas: ['urn:ietf:params:scim:api:messages:2.0:Error'], status: `${status}`, detail },
})
const same = (a, b) => a.toLowerCase() === b.toLowerCase()

export function create(accounts, account) {
  if (typeof account.userName !== 'string') return failure(400, 'A user needs a userName')
  const taken = [...accounts.values()].some(
    (it) => same(it.userName, account.userName) || (it.externalId !== undefined && it.externalId === account.externalId),
  )
  if (taken) return failure(409, 'The userName or the externalId is taken')
  const created = { ...account, id: randomUUID() }
  accounts.set(created.id, created)
  return { status: 201, body: created }
}

function list(accounts, filter) {
  const all = [...accounts.values()]
  const wanted = filter === null ? null : FILTER.exec(filter)
  if (filter !== null && wanted === null) return failure(400, 'Only userName eq and externalId eq are known')
  const value = wanted?.[2].replace(/\\(.)/g, '$1')
  const found =
    wanted === null ? all : all.filter((it) => (wanted[1] === 'userName' ? same(it.userName, value) : it.externalId === value))
  return { status: 200, body: { schemas: ['urn:ietf:params:scim:api:messages:2.0:ListResponse'], totalResults: found.length, Resources: found } }
}

function change(accounts, id, method, body, patch) {
  const account = accounts.get(id)
  if (account === undefined) return failure(404, 'No such user')
  switch (method) {
    case 'GET':
      return { status: 200, body: account }
    case 'PUT':
      accounts.set(id, { ...body, id })
      return { status: 200, body: accounts.get(id) }
    case 'PATCH': {
      if (!patch) return failure(501, 'Not supported, see ServiceProviderConfig')
      if (!body.Operations?.every(({ path }) => ATTRIBUTES.includes(path))) return failure(400, 'An operation names an attribute that is not kept')
      const changed = { ...account }
      for (const { op, path, value } of body.Operations) {
        if (op.toLowerCase() === 'remove') delete changed[path]
        else changed[path] = value
      }
      if (changed.userName === undefined) return failure(400, 'A user needs a userName')
      accounts.set(id, changed)
      return { status: 200, body: accounts.get(id) }
    }
    case 'DELETE':
      accounts.delete(id)
      return { status: 204 }
    default:
      return failure(405, 'Not known')
  }
}

/** Answers one call, whose [path] is what follows the SCIM URL, such as `/Users/<id>`. Without [patch] the caller has to `PUT`. */
export function serve(accounts, { method, path, filter, body, patch = true }) {
  const [resource, id] = path.slice(1).split('/').map(decodeURIComponent)
  if (resource === 'ServiceProviderConfig') return { status: 200, body: { patch: { supported: patch }, filter: { supported: true, maxResults: 200 } } }
  if (resource !== 'Users') return failure(404, 'Only users are kept')
  if (id !== undefined) return change(accounts, id, method, body, patch)
  return method === 'POST' ? create(accounts, body) : list(accounts, filter)
}
