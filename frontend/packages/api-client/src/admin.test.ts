import { describe, expect, test } from 'vitest'
import { createAdminClient, lacksFeature, PRECONDITION_FAILED, reachedUserLimit } from './admin'
import { ApiError } from './client'

interface Sent {
  path: string
  init: RequestInit
}

function recording(response: () => Response) {
  const sent: Sent[] = []
  const client = createAdminClient({
    version: '1.4.0',
    cookies: () => '__Host-csrf=token-value',
    fetch: async (input, init) => {
      sent.push({ path: String(input), init: init ?? {} })
      return response()
    },
  })
  return { client, sent }
}

const json = (body: unknown, status = 200, etag: string | null = null) => {
  const headers = new Headers({ 'Content-Type': 'application/json' })
  if (etag !== null) headers.set('ETag', etag)
  return new Response(JSON.stringify(body), { status, headers })
}

const empty = (etag: string | null = null) => new Response(null, { status: 204, headers: etag === null ? {} : { ETag: etag } })

const header = (sent: Sent | undefined, name: string) => new Headers(sent?.init.headers).get(name)

const POLICY = { mfaForUsers: true, passkeyRequired: false, sessionIdleSeconds: 1800, sessionAbsoluteSeconds: 43200 }

describe('groups', () => {
  test('each call goes to its path with its method and body', async () => {
    const { client, sent } = recording(() => empty('"1"'))
    await client.changeGroup('g1', { name: 'Sales', description: null }, '"0"')
    await client.deleteGroup('g1')
    await client.addGroupMembers('g1', ['u1'])
    await client.removeGroupMembers('g1', ['u1'])
    await client.assignGroups('s1', ['g1'])
    await client.unassignGroups('s1', ['g1'])
    expect(sent.map((it) => `${it.init.method} ${it.path} ${String(it.init.body)}`)).toEqual([
      'PUT /api/admin/groups/g1 {"name":"Sales","description":null}',
      'DELETE /api/admin/groups/g1 undefined',
      'POST /api/admin/groups/g1/members {"userIds":["u1"]}',
      'POST /api/admin/groups/g1/members/removal {"userIds":["u1"]}',
      'POST /api/admin/service-providers/s1/groups {"groupIds":["g1"]}',
      'POST /api/admin/service-providers/s1/groups/removal {"groupIds":["g1"]}',
    ])
    expect(header(sent[0], 'If-Match')).toBe('"0"')
  })

  test('the pages of members follow the id of the page before', async () => {
    const { client, sent } = recording(() => json({ users: [], next: null }))
    await client.listGroupMembers('g1')
    await client.listGroupMembers('g1', 'u&1')
    expect(sent.map((it) => it.path)).toEqual(['/api/admin/groups/g1/members', '/api/admin/groups/g1/members?after=u%261'])
  })

  test('a group comes with its version, and one without fails', async () => {
    const group = { id: 'g1', name: 'Sales', description: null, members: 0, serviceProviders: [] }
    await expect(recording(() => json(group, 200, '"3"')).client.getGroup('g1')).resolves.toEqual({ group, version: '"3"' })
    await expect(recording(() => json(group)).client.getGroup('g1')).rejects.toThrow('version')
    await expect(recording(() => empty()).client.changeGroup('g1', { name: 'Sales' }, '"3"')).rejects.toThrow('version')
  })

  test('lists come out of their envelope, and a new group answers its id', async () => {
    const summary = { id: 'g1', name: 'Sales', description: null, members: 2 }
    await expect(recording(() => json({ groups: [summary] })).client.listGroups()).resolves.toEqual([summary])
    await expect(recording(() => json({ groups: [summary] })).client.listAssignedGroups('s1')).resolves.toEqual([summary])
    await expect(recording(() => json({ id: 'g1' }, 201)).client.createGroup({ name: 'Sales' })).resolves.toBe('g1')
  })
})

describe('the directory', () => {
  test('each call goes to its path with its method and body', async () => {
    const { client, sent } = recording(() => json({ id: 't1', token: 'secret', expiresAt: '2027-03-01T00:00:00Z' }))
    await expect(client.createDirectoryToken({ name: 'Okta', days: 90 })).resolves.toMatchObject({ token: 'secret' })
    await client.getDirectory()
    await client.revokeDirectoryToken('t/1')
    await client.disconnectDirectory()
    expect(sent.map((it) => `${it.init.method} ${it.path} ${String(it.init.body)}`)).toEqual([
      'POST /api/admin/directory/tokens {"name":"Okta","days":90}',
      'GET /api/admin/directory undefined',
      'DELETE /api/admin/directory/tokens/t%2F1 undefined',
      'POST /api/admin/directory/disconnection undefined',
    ])
  })
})

describe('an import of users', () => {
  test('is uploaded under a fixed file name, read, started and stopped', async () => {
    const answers = [json({ id: 'i/1' }, 201), json({ latest: null }), empty(), empty()]
    const { client, sent } = recording(() => answers.shift() ?? empty())
    await expect(client.uploadUserImport(new File(['email\n'], 'leavers.csv', { type: 'text/csv' }))).resolves.toBe('i/1')
    await expect(client.getLatestUserImport()).resolves.toBeNull()
    await client.startUserImport('i/1')
    await client.cancelUserImport('i/1')
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual([
      'POST /api/admin/user-imports',
      'GET /api/admin/user-imports',
      'POST /api/admin/user-imports/i%2F1/confirmation',
      'POST /api/admin/user-imports/i%2F1/cancellation',
    ])
    const file = (sent[0]?.init.body as FormData).get('file') as File
    expect([file.name, await file.text()]).toEqual(['users.csv', 'email\n'])
  })
})

describe('provisioning', () => {
  test('is read, connected, checked, turned on, paused, synced and removed below its service', async () => {
    const answers = [json({ connection: null, people: 3 })]
    const { client, sent } = recording(() => answers.shift() ?? empty())
    await expect(client.getProvisioning('a/1')).resolves.toEqual({ connection: null, people: 3 })
    await client.connectProvisioning('a/1', { url: 'https://service.example/scim', token: 'secret' })
    await client.checkProvisioning('a/1')
    await client.activateProvisioning('a/1')
    await client.pauseProvisioning('a/1')
    await client.syncProvisioning('a/1')
    await client.removeProvisioning('a/1')
    const path = '/api/admin/service-providers/a%2F1/provisioning'
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual([
      `GET ${path}`,
      `PUT ${path}`,
      `POST ${path}/check`,
      `POST ${path}/activation`,
      `POST ${path}/pause`,
      `POST ${path}/sync`,
      `DELETE ${path}`,
    ])
    expect(sent[1]?.init.body).toBe('{"url":"https://service.example/scim","token":"secret"}')
  })
})

describe('users', () => {
  test('the users are listed by what narrows them and from the page asked for', async () => {
    const { client, sent } = recording(() => json({ users: [], next: null }))
    await client.listUsers()
    await client.listUsers({ role: 'USER', status: undefined, groupId: 'g1' }, 100)
    expect(sent.map((it) => it.path)).toEqual([
      '/api/admin/users',
      '/api/admin/users?role=USER&groupId=g1&offset=100',
    ])
  })

  test('who waits for a link and who holds one come a hundred at a time, and the count reads one alone', async () => {
    const { client, sent } = recording(() => json({ users: [], total: 243 }))
    await client.listLinkUsers('MISSING')
    await client.listLinkUsers('LIVE', 100)
    await expect(client.countAwaitingLink()).resolves.toBe(243)
    expect(sent.map((it) => it.path)).toEqual([
      '/api/admin/users?activationLink=MISSING&limit=100',
      '/api/admin/users?activationLink=LIVE&limit=100&offset=100',
      '/api/admin/users?activationLink=MISSING&limit=1',
    ])
  })

  test('a search sends the whole login in the body, not the URL, and answers the hits', async () => {
    const hit = { id: 'a1', role: 'USER', status: 'ACTIVE' }
    const { client, sent } = recording(() => json({ users: [hit] }))
    await expect(client.searchUsers('alice@acme.test')).resolves.toEqual([hit])
    expect(sent[0]?.path).toBe('/api/admin/users/search')
    expect(sent[0]?.init.method).toBe('POST')
    expect(sent[0]?.init.body).toBe('{"login":"alice@acme.test"}')
  })

  test('an invitation answers the id of the new user', async () => {
    const { client, sent } = recording(() => json({ id: 'b2' }, 201))
    await expect(client.inviteUser({ email: 'new@acme.test', role: 'USER' })).resolves.toEqual({ id: 'b2' })
    expect(sent[0]?.init.body).toBe('{"email":"new@acme.test","role":"USER"}')
  })

  test('a username is set and taken away with the same call, which names the field either way', async () => {
    const { client, sent } = recording(() => empty())
    await client.changeUsername('u/1', '00123')
    await client.changeUsername('u/1', null)
    expect(sent.map((it) => `${it.init.method} ${it.path} ${String(it.init.body)}`)).toEqual([
      'PUT /api/admin/users/u%2F1/username {"username":"00123"}',
      'PUT /api/admin/users/u%2F1/username {"username":null}',
    ])
  })

  test('an added email is taken away by a DELETE', async () => {
    const { client, sent } = recording(() => empty())
    await client.removeUserEmail('u/1')
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual(['DELETE /api/admin/users/u%2F1/email'])
  })

  test('the links of users without an email are asked for by a POST, whose answer holds the tokens', async () => {
    const link = { userId: 'u/1', username: '00123', name: null, token: 'secret', expiresAt: '2026-11-06T09:00:00Z' }
    const activation = recording(() => json({ links: [link] }))
    expect(await activation.client.issueActivationLinks(['u/1'])).toEqual([link])
    const reset = recording(() => json(link))
    expect(await reset.client.issueResetLink('u/1')).toEqual(link)
    expect([...activation.sent, ...reset.sent].map((it) => `${it.init.method} ${it.path} ${String(it.init.body)}`)).toEqual([
      'POST /api/admin/users/activation-links {"userIds":["u/1"]}',
      'POST /api/admin/users/u%2F1/reset-link undefined',
    ])
  })

  test('each change goes to its path with its method and echoes the CSRF cookie', async () => {
    const { client, sent } = recording(() => empty())
    await client.resendInvitation('u1')
    await client.changeRole('u1', 'TENANT_ADMIN')
    await client.blockUser('u1')
    await client.unblockUser('u1')
    await client.resetMfa('u1')
    await client.eraseUser('u1')
    await client.endUserSessions('u1')
    await client.endAllSessions()
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual([
      'POST /api/admin/users/u1/invitation',
      'PUT /api/admin/users/u1/role',
      'POST /api/admin/users/u1/block',
      'POST /api/admin/users/u1/unblock',
      'POST /api/admin/users/u1/mfa-reset',
      'DELETE /api/admin/users/u1',
      'DELETE /api/admin/users/u1/sessions',
      'DELETE /api/admin/sessions',
    ])
    expect(sent[1]?.init.body).toBe('{"role":"TENANT_ADMIN"}')
    expect(sent.map((it) => header(it, 'X-CSRF-Token'))).toEqual(Array(8).fill('token-value'))
  })

  test('an id cannot leave the path it belongs to', async () => {
    const { client, sent } = recording(() => empty())
    await client.eraseUser('../sessions')
    await client.blockUser('../../policy')
    expect(sent.map((it) => it.path)).toEqual(['/api/admin/users/..%2Fsessions', '/api/admin/users/..%2F..%2Fpolicy/block'])
  })
})

describe('the policy', () => {
  test('is read with its version from the ETag', async () => {
    const { client, sent } = recording(() => json(POLICY, 200, '"7"'))
    await expect(client.getPolicy()).resolves.toEqual({ policy: POLICY, version: '"7"' })
    expect(sent[0]?.init.method).toBe('GET')
    expect(header(sent[0], 'X-CSRF-Token')).toBeNull()
  })

  test('without a version it is not taken, since no save could follow', async () => {
    const { client } = recording(() => json(POLICY))
    await expect(client.getPolicy()).rejects.toThrow('without its version')
  })

  test('is saved with the version it was read with, and answers the new one', async () => {
    const { client, sent } = recording(() => empty('"8"'))
    await expect(client.savePolicy(POLICY, '"7"')).resolves.toBe('"8"')
    expect(sent[0]?.init.method).toBe('PUT')
    expect(sent[0]?.path).toBe('/api/admin/policy')
    expect(header(sent[0], 'If-Match')).toBe('"7"')
    expect(header(sent[0], 'X-CSRF-Token')).toBe('token-value')
    expect(sent[0]?.init.body).toBe(JSON.stringify(POLICY))
  })

  test('a save answered without the new version fails, since the next save would have none to send', async () => {
    const { client } = recording(() => empty())
    await expect(client.savePolicy(POLICY, '"7"')).rejects.toThrow('without its version')
  })

  test('a save after someone else saved is refused with 412', async () => {
    const { client } = recording(() => new Response(null, { status: PRECONDITION_FAILED }))
    const refused = await client.savePolicy(POLICY, '"6"').catch((error: unknown) => error)
    expect(refused).toBeInstanceOf(ApiError)
    expect((refused as ApiError).status).toBe(412)
  })
})

describe('the policy reset', () => {
  test('sends the version it was read with and answers the new one', async () => {
    const { client, sent } = recording(() => empty('"9"'))
    await expect(client.resetPolicy('"8"')).resolves.toBe('"9"')
    expect(`${sent[0]?.init.method} ${sent[0]?.path}`).toBe('POST /api/admin/policy/reset')
    expect(header(sent[0], 'If-Match')).toBe('"8"')
    expect(header(sent[0], 'X-CSRF-Token')).toBe('token-value')
    expect(sent[0]?.init.body).toBeUndefined()
  })

  test('answered without the new version fails', async () => {
    const { client } = recording(() => empty())
    await expect(client.resetPolicy('"8"')).rejects.toThrow('without its version')
  })
})

describe('the entitlements', () => {
  const FREE = { plan: 'FREE', features: [], limits: { MAX_USERS: 100 }, usage: { MAX_USERS: 7 }, salesContact: 'mailto:sales@idp.test' }

  test('are read as the server answers them', async () => {
    const { client, sent } = recording(() => json(FREE))
    await expect(client.getEntitlements()).resolves.toEqual(FREE)
    expect(`${sent[0]?.init.method} ${sent[0]?.path}`).toBe('GET /api/admin/entitlements')
  })

  test('a refusal for the plan and one for the user limit are told apart from other refusals', async () => {
    const refusal = (status: number, error: string) => recording(() => json({ error }, status)).client.inviteUser({ email: 'x@acme.test', role: 'USER' })
    const lacking = await refusal(403, 'feature_required').catch((error: unknown) => error)
    const stale = await refusal(403, 'reauthentication_required').catch((error: unknown) => error)
    const full = await refusal(409, 'user_limit_reached').catch((error: unknown) => error)
    const taken = await refusal(409, 'other').catch((error: unknown) => error)

    expect([lacking, stale, full, taken].map(lacksFeature)).toEqual([true, false, false, false])
    expect([lacking, stale, full, taken].map(reachedUserLimit)).toEqual([false, false, true, false])
    expect(lacksFeature(new Error('offline'))).toBe(false)
  })
})

const SP_ID = '0b9f7e3c-5a1d-4c2e-8f6b-2d4a9c1e7b30'
const SETTINGS = { nameIdFormat: 'PERSISTENT', signedPart: 'ASSERTION', signatureAlgorithm: 'RSA_PSS_SHA256', attributes: ['EMAIL'] } as const
const SERVICE_PROVIDER = {
  id: SP_ID,
  entityId: 'https://sp.example/saml',
  name: 'Wiki',
  acs: [{ index: 0, url: 'https://sp.example/saml/acs', isDefault: true }],
  authnRequestsSigned: false,
  signingCertificates: [],
  settings: { ...SETTINGS, attributes: [...SETTINGS.attributes] },
}

describe('Service Providers', () => {
  test('are listed by the list the server answers', async () => {
    const summary = { id: SP_ID, entityId: 'https://sp.example/saml', name: 'Wiki' }
    const { client, sent } = recording(() => json({ serviceProviders: [summary] }))
    await expect(client.listServiceProviders()).resolves.toEqual([summary])
    expect(`${sent[0]?.init.method} ${sent[0]?.path}`).toBe('GET /api/admin/service-providers')
  })

  test('are registered from a multipart form whose file carries a fixed name, not the one of the browser', async () => {
    const { client, sent } = recording(() => json({ id: SP_ID }, 201))
    const file = new File(['<md:EntityDescriptor/>'], '../../etc/passwd', { type: 'text/xml' })
    await expect(client.registerServiceProvider('Wiki', file)).resolves.toBe(SP_ID)
    expect(`${sent[0]?.init.method} ${sent[0]?.path}`).toBe('POST /api/admin/service-providers')
    const form = sent[0]?.init.body
    expect(form).toBeInstanceOf(FormData)
    expect((form as FormData).get('name')).toBe('Wiki')
    const metadata = (form as FormData).get('metadata') as File
    expect(metadata.name).toBe('metadata.xml')
    expect(await metadata.text()).toBe('<md:EntityDescriptor/>')
    expect(header(sent[0], 'Content-Type')).toBeNull()
    expect(header(sent[0], 'X-CSRF-Token')).toBe('token-value')
  })

  test('a file the server refuses is answered with its status', async () => {
    const { client } = recording(() => new Response(null, { status: 422 }))
    const refused = await client.registerServiceProvider('Wiki', new Blob(['not metadata'])).catch((error: unknown) => error)
    expect((refused as ApiError).status).toBe(422)
  })

  test('one is read with the version of its settings from the ETag', async () => {
    const { client, sent } = recording(() => json(SERVICE_PROVIDER, 200, '"2"'))
    await expect(client.getServiceProvider(SP_ID)).resolves.toEqual({ serviceProvider: SERVICE_PROVIDER, version: '"2"' })
    expect(sent[0]?.path).toBe(`/api/admin/service-providers/${SP_ID}`)
  })

  test('without a version it is not taken, since no save of its settings could follow', async () => {
    const { client } = recording(() => json(SERVICE_PROVIDER))
    await expect(client.getServiceProvider(SP_ID)).rejects.toThrow('without the version')
  })

  test('the settings are saved with the version they were read with, and a save over a newer one gets 412', async () => {
    const answers = [empty('"3"'), new Response(null, { status: PRECONDITION_FAILED })]
    const { client, sent } = recording(() => answers.shift() ?? empty())
    const settings = { ...SETTINGS, attributes: [...SETTINGS.attributes] }
    await expect(client.saveServiceProviderSettings(SP_ID, settings, '"2"')).resolves.toBe('"3"')
    expect(`${sent[0]?.init.method} ${sent[0]?.path}`).toBe(`PUT /api/admin/service-providers/${SP_ID}/settings`)
    expect(header(sent[0], 'If-Match')).toBe('"2"')
    expect(sent[0]?.init.body).toBe(JSON.stringify(settings))
    const refused = await client.saveServiceProviderSettings(SP_ID, settings, '"2"').catch((error: unknown) => error)
    expect((refused as ApiError).status).toBe(412)
  })

  test('a save of the settings answered without the new version fails', async () => {
    const { client } = recording(() => empty())
    const settings = { ...SETTINGS, attributes: [...SETTINGS.attributes] }
    await expect(client.saveServiceProviderSettings(SP_ID, settings, '"2"')).rejects.toThrow('without their version')
  })

  test('users are listed, assigned and revoked by a list of IDs in one request each', async () => {
    const page = { users: [{ id: 'u1', email: 'u1@acme.test', name: null, role: 'USER', status: 'ACTIVE' }], next: 'u1' }
    const answers = [json(page), json({ users: [], next: null }), empty(), empty(), empty()]
    const { client, sent } = recording(() => answers.shift() ?? empty())
    await expect(client.listAssignedUsers(SP_ID)).resolves.toEqual(page)
    await client.listAssignedUsers(SP_ID, 'u1')
    await client.assignUsers(SP_ID, ['u1', 'u2'])
    await client.unassignUsers(SP_ID, ['u2'])
    await client.removeServiceProvider(SP_ID)
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual([
      `GET /api/admin/service-providers/${SP_ID}/users`,
      `GET /api/admin/service-providers/${SP_ID}/users?after=u1`,
      `POST /api/admin/service-providers/${SP_ID}/users`,
      `POST /api/admin/service-providers/${SP_ID}/users/removal`,
      `DELETE /api/admin/service-providers/${SP_ID}`,
    ])
    expect(sent[2]?.init.body).toBe('{"userIds":["u1","u2"]}')
    expect(sent[3]?.init.body).toBe('{"userIds":["u2"]}')
  })

  test('an id cannot leave the path it belongs to', async () => {
    const { client, sent } = recording(() => empty())
    await client.removeServiceProvider('../../signing-keys')
    expect(sent[0]?.path).toBe('/api/admin/service-providers/..%2F..%2Fsigning-keys')
  })
})

describe('the signing keys', () => {
  test('are listed, and a rotation starts and completes', async () => {
    const key = { id: 'k1', status: 'ACTIVE', sha256Fingerprint: 'AB:CD', notAfter: '2027-11-04T00:00:00Z', createdAt: '2026-11-04T00:00:00Z' }
    const answers = [json({ keys: [key] }), json({ id: 'k2' }, 201), empty()]
    const { client, sent } = recording(() => answers.shift() ?? empty())
    await expect(client.listSigningKeys()).resolves.toEqual([key])
    await expect(client.startKeyRotation()).resolves.toBe('k2')
    await client.completeKeyRotation()
    expect(sent.map((it) => `${it.init.method} ${it.path}`)).toEqual([
      'GET /api/admin/signing-keys',
      'POST /api/admin/signing-keys/rotation',
      'POST /api/admin/signing-keys/rotation/completion',
    ])
  })
})

describe('the journal', () => {
  const page = { entries: [], names: {}, next: null }

  test('starts at the newest records with the limit of the server', async () => {
    const { client, sent } = recording(() => json(page))
    await expect(client.readAuditJournal()).resolves.toEqual(page)
    expect(sent[0]?.path).toBe('/api/admin/audit')
  })

  test('goes on from the cursor of the page before and keeps the target, each value with its pair', async () => {
    const { client, sent } = recording(() => json(page))
    await client.readAuditJournal({
      after: { before: '2026-11-04T09:00:00.123456Z', beforeId: 'e1' },
      target: { type: 'SERVICE_PROVIDER', id: SP_ID },
    })
    const url = new URL(sent[0]?.path ?? '', 'https://acme.idp.test')
    expect(url.pathname).toBe('/api/admin/audit')
    expect(Object.fromEntries(url.searchParams)).toEqual({
      before: '2026-11-04T09:00:00.123456Z',
      beforeId: 'e1',
      targetType: 'SERVICE_PROVIDER',
      targetId: SP_ID,
    })
  })

  test('asks for a person, a kind, a time and a reference when they narrow it', async () => {
    const { client, sent } = recording(() => json(page))
    const time = { from: '2026-11-01T00:00:00.000Z', until: '2026-12-01T00:00:00.000Z' }
    await client.readAuditJournal({ person: 'u1', kind: 'SIGN_INS', ...time, reference: 'K7QM-3XRD' })
    expect(Object.fromEntries(new URL(sent[0]?.path ?? '', 'https://acme.idp.test').searchParams)).toEqual({
      personId: 'u1',
      kind: 'SIGN_INS',
      from: '2026-11-01T00:00:00.000Z',
      until: '2026-12-01T00:00:00.000Z',
      reference: 'K7QM-3XRD',
    })
  })

  test('a value the server refuses is answered with 400', async () => {
    const { client } = recording(() => new Response(null, { status: 400 }))
    const refused = await client.readAuditJournal({ target: { type: 'USER', id: 'not-an-id' } }).catch((error: unknown) => error)
    expect((refused as ApiError).status).toBe(400)
  })
})
