import { describe, expect, test } from 'vitest'
import { ApiError } from './client'
import { createOpsClient } from './ops'

interface Sent {
  path: string
  init: RequestInit
}

function recording(response: () => Response) {
  const sent: Sent[] = []
  const client = createOpsClient({
    version: '1.4.0',
    cookies: () => 'XSRF-TOKEN=stale; __Host-csrf=ops-token',
    fetch: async (input, init) => {
      sent.push({ path: String(input), init: init ?? {} })
      return response()
    },
  })
  return { client, sent }
}

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

const header = (sent: Sent | undefined, name: string) => new Headers(sent?.init.headers).get(name)

const SESSION = { id: '0b4f3c1e-7a52-4d9e-9a3c-5f0e2d8b6a41', displayName: 'Olga Operator' }

describe('the client of ops', () => {
  test('the catalog escapes ids and keys in its paths', async () => {
    const { client, sent } = recording(() => new Response(null, { status: 204 }))
    await client.suspendProduct('a/b')
    await client.revokeProductKey('a/b', 'k/../x')
    await client.listCatalogChanges('SCHEDULED')
    await client.vetoCatalogChange('c/d', 'no')
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual([
      'POST /api/products/a%2Fb/suspend',
      'DELETE /api/products/a%2Fb/keys/k%2F..%2Fx',
      'GET /api/catalog-changes?status=SCHEDULED',
      'POST /api/catalog-changes/c%2Fd/veto',
    ])
  })

  test('a call that changes something echoes the CSRF cookie in its header', async () => {
    const { client, sent } = recording(() => new Response(null, { status: 204 }))
    await client.logout()
    expect(sent[0]?.path).toBe('/api/session')
    expect(sent[0]?.init.method).toBe('DELETE')
    expect(header(sent[0], 'X-CSRF-Token')).toBe('ops-token')
    expect(header(sent[0], 'X-XSRF-TOKEN')).toBeNull()
  })

  test('a login asks for options, then sends the assertion and answers the operator', async () => {
    const assertion = { credentialId: 'c', userHandle: 'u', authenticatorData: 'a', clientDataJson: 'j', signature: 's' }
    const { client, sent } = recording(() => json(SESSION))
    await client.loginOptions()
    await expect(client.login(assertion)).resolves.toEqual(SESSION)
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual(['POST /api/session/options', 'POST /api/session'])
    expect(JSON.parse(String(sent[1]?.init.body))).toEqual(assertion)
  })

  test('the token of an enrolment travels in the body, never in the path', async () => {
    const { client, sent } = recording(() => new Response(null, { status: 204 }))
    await client.enrolmentOptions('token/../x')
    await client.enrol({ token: 'token/../x', attestationObject: 'o', clientDataJson: 'j', label: null })
    expect(sent.map((it) => it.path)).toEqual(['/api/enrolment/options', '/api/enrolment'])
    expect(JSON.parse(String(sent[0]?.init.body))).toEqual({ token: 'token/../x' })
    expect(JSON.parse(String(sent[1]?.init.body))).toMatchObject({ token: 'token/../x', attestationObject: 'o' })
  })

  test('the environment and the session are reads', async () => {
    const { client, sent } = recording(() => json({ label: 'staging' }))
    await expect(client.getEnvironment()).resolves.toEqual({ label: 'staging' })
    await client.getSession()
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual(['GET /api/environment', 'GET /api/session'])
    expect(header(sent[0], 'X-CSRF-Token')).toBeNull()
  })

  test('a session that ended is a refusal with its status', async () => {
    const { client } = recording(() => new Response(null, { status: 401 }))
    await expect(client.getSession()).rejects.toEqual(new ApiError(401, null))
  })

  test('each operation of the pages calls its path of the contract', async () => {
    const { client, sent } = recording(() => new Response(null, { status: 204 }))
    const id = '7c1f'
    await client.listOwnPasskeys()
    await client.ownPasskeyOptions()
    await client.addOwnPasskey({ attestationObject: 'o', clientDataJson: 'j', label: null })
    await client.removeOwnPasskey(id)
    await client.listOperators()
    await client.listOperatorChanges()
    await client.listOperatorChanges('PENDING')
    await client.submitOperatorChange({ kind: 'REMOVE', operatorId: id })
    await client.getOperatorChange(id)
    await client.approveOperatorChange(id)
    await client.rejectOperatorChange(id, 'not ours')
    await client.vetoOperatorChange(id, 'not now')
    await client.cancelOperatorChange(id)
    await client.requestTenant({ companyName: 'Acme', contact: 'a@acme.test', plan: 'FREE' })
    await client.requestTenantEntitlements(id, { plan: 'HUB', grants: [], overrides: {} })
    await client.requestAdminReinvite(id, 'a@acme.test')
    await client.listRequests()
    await client.listRequests('APPROVED')
    await client.listRequests(undefined, { before: '2026-12-01T00:00:00Z', beforeId: 'r1' })
    await client.listTenants()
    await client.listTenants({ search: 'a&b', statuses: ['ACTIVE', 'SUSPENDED'], plan: 'FREE' }, { before: '2026-12-01T00:00:00Z', beforeId: 't1' })
    await client.getRequest(id)
    await client.approveRequest(id)
    await client.rejectRequest(id, 'unknown customer')
    await client.vetoRequest(id, 'wrong address')
    await client.cancelRequest(id)
    await client.getTenant(id)
    await client.suspendTenant(id)
    await client.resumeTenant(id)
    await client.offboardTenant(id)
    await client.cancelOffboarding(id)
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual([
      'GET /api/me/passkeys',
      'POST /api/me/passkeys/options',
      'POST /api/me/passkeys',
      'DELETE /api/me/passkeys/7c1f',
      'GET /api/operators',
      'GET /api/operator-changes',
      'GET /api/operator-changes?status=PENDING',
      'POST /api/operator-changes',
      'GET /api/operator-changes/7c1f',
      'POST /api/operator-changes/7c1f/approve',
      'POST /api/operator-changes/7c1f/reject',
      'POST /api/operator-changes/7c1f/veto',
      'POST /api/operator-changes/7c1f/cancel',
      'POST /api/requests/tenants',
      'POST /api/tenants/7c1f/requests/entitlements',
      'POST /api/tenants/7c1f/requests/admin-reinvite',
      'GET /api/requests',
      'GET /api/requests?status=APPROVED',
      'GET /api/requests?before=2026-12-01T00%3A00%3A00Z&beforeId=r1',
      'GET /api/tenants',
      'GET /api/tenants?search=a%26b&status=ACTIVE&status=SUSPENDED&plan=FREE&before=2026-12-01T00%3A00%3A00Z&beforeId=t1',
      'GET /api/requests/7c1f',
      'POST /api/requests/7c1f/approve',
      'POST /api/requests/7c1f/reject',
      'POST /api/requests/7c1f/veto',
      'POST /api/requests/7c1f/cancel',
      'GET /api/tenants/7c1f',
      'POST /api/tenants/7c1f/suspend',
      'POST /api/tenants/7c1f/resume',
      'POST /api/tenants/7c1f/offboarding',
      'DELETE /api/tenants/7c1f/offboarding',
    ])
    expect(JSON.parse(String(sent[10]?.init.body))).toEqual({ reason: 'not ours' })
    expect(JSON.parse(String(sent[11]?.init.body))).toEqual({ reason: 'not now' })
    expect(JSON.parse(String(sent[15]?.init.body))).toEqual({ contact: 'a@acme.test' })
    expect(JSON.parse(String(sent[23]?.init.body))).toEqual({ reason: 'unknown customer' })
    expect(JSON.parse(String(sent[24]?.init.body))).toEqual({ reason: 'wrong address' })
  })

  test('an id from a page never leaves its segment of the path', async () => {
    const { client, sent } = recording(() => json({}))
    await client.getRequest('../operators')
    await client.getTenant('a/b')
    await client.getOperatorChange('x?y')
    expect(sent.map((it) => it.path)).toEqual(['/api/requests/..%2Foperators', '/api/tenants/a%2Fb', '/api/operator-changes/x%3Fy'])
  })
})
