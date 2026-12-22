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
    cookies: () => '__Host-csrf=app-token; XSRF-TOKEN=ops-token',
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
  test('a call that changes something echoes the CSRF cookie of ops in its header, not the one of app', async () => {
    const { client, sent } = recording(() => new Response(null, { status: 204 }))
    await client.logout()
    expect(sent[0]?.path).toBe('/api/session')
    expect(sent[0]?.init.method).toBe('DELETE')
    expect(header(sent[0], 'X-XSRF-TOKEN')).toBe('ops-token')
    expect(header(sent[0], 'X-CSRF-Token')).toBeNull()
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
    expect(header(sent[0], 'X-XSRF-TOKEN')).toBeNull()
  })

  test('a session that ended is a refusal with its status', async () => {
    const { client } = recording(() => new Response(null, { status: 401 }))
    await expect(client.getSession()).rejects.toEqual(new ApiError(401, null))
  })
})
