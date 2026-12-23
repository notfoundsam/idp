import { ApiError } from '@idp/api-client'
import { describe, expect, test } from 'vitest'
import { AnotherOperator, MissingReason, PasskeysUnsupported, problemOf } from './api'
import { ENROLMENT_OPTIONS, fakeCredentials, LOGIN_OPTIONS, opsWith, refused, SESSION } from './testing'

describe('the login', () => {
  test('answers the challenge of ops with a discoverable passkey and answers the operator', async () => {
    const authenticator = fakeCredentials()
    const { ops, answer, calls } = opsWith(authenticator.credentials)
    answer('loginOptions', LOGIN_OPTIONS)
    answer('login', SESSION)
    await expect(ops.logIn()).resolves.toEqual(SESSION)
    expect(authenticator.asked.get[0]?.publicKey?.rpId).toBe('ops.idp.test')
    expect(authenticator.asked.get[0]?.publicKey?.allowCredentials).toBeUndefined()
    expect(calls.map((it) => it.operation)).toEqual(['loginOptions', 'login'])
    expect(calls[1]?.args[0]).toEqual({ credentialId: 'AQI', userHandle: 'Aw', authenticatorData: 'BA', clientDataJson: 'BQ', signature: 'Bg' })
  })

  test('calls nothing in a browser without passkeys', async () => {
    const { ops, calls } = opsWith(null)
    expect(ops.supportsPasskeys).toBe(false)
    await expect(ops.logIn()).rejects.toThrow(PasskeysUnsupported)
    expect(calls).toEqual([])
  })

  test('a dismissed prompt sends no assertion', async () => {
    const { ops, answer, calls } = opsWith(fakeCredentials({ cancel: true }).credentials)
    answer('loginOptions', LOGIN_OPTIONS)
    await expect(ops.logIn()).rejects.toThrow(DOMException)
    expect(calls.map((it) => it.operation)).toEqual(['loginOptions'])
  })
})

describe('the enrolment', () => {
  test('creates a passkey named after the address of the operator and sends it with the token and the label', async () => {
    const authenticator = fakeCredentials()
    const { ops, answer, calls } = opsWith(authenticator.credentials)
    answer('enrolmentOptions', ENROLMENT_OPTIONS)
    answer('enrol', 'empty')
    await ops.enrol('the-token', '  Laptop  ')
    expect(calls[0]).toEqual({ operation: 'enrolmentOptions', args: ['the-token'] })
    expect(authenticator.asked.create[0]?.publicKey?.user.name).toBe('olga@ops.test')
    expect(authenticator.asked.create[0]?.publicKey?.rp.id).toBe('ops.idp.test')
    expect(calls[1]?.args[0]).toEqual({ token: 'the-token', attestationObject: 'Bw', clientDataJson: 'CA', label: 'Laptop' })
  })

  test('a blank label is none, and a long one is cut to what the contract takes', async () => {
    const { ops, answer, calls } = opsWith()
    answer('enrolmentOptions', ENROLMENT_OPTIONS, ENROLMENT_OPTIONS)
    answer('enrol', 'empty', 'empty')
    await ops.enrol('t', '   ')
    await ops.enrol('t', 'x'.repeat(100))
    expect((calls[1]?.args[0] as { label: string | null }).label).toBeNull()
    expect((calls[3]?.args[0] as { label: string }).label).toHaveLength(80)
  })

  test('a refused link creates no passkey', async () => {
    const authenticator = fakeCredentials()
    const { ops, answer } = opsWith(authenticator.credentials)
    answer('enrolmentOptions', refused(422))
    await expect(ops.enrol('spent', '')).rejects.toEqual(refused(422))
    expect(authenticator.asked.create).toEqual([])
  })
})

describe('an ended session', () => {
  test('tells every listener on a refusal of 401 and passes the refusal on, and no other refusal', async () => {
    const { ops, answer } = opsWith()
    let told = 0
    const stop = ops.onSessionEnded(() => told++)
    answer('listOperators', refused(401), refused(403), refused(401))
    await expect(ops.client.listOperators()).rejects.toEqual(refused(401))
    await expect(ops.client.listOperators()).rejects.toEqual(refused(403))
    expect(told).toBe(1)
    stop()
    await expect(ops.client.listOperators()).rejects.toEqual(refused(401))
    expect(told).toBe(1)
  })
})

describe('a new passkey', () => {
  test('follows a passkey login of the session, then is created and sent with its label', async () => {
    const authenticator = fakeCredentials()
    const { ops, answer, calls } = opsWith(authenticator.credentials)
    answer('loginOptions', LOGIN_OPTIONS)
    answer('login', SESSION)
    answer('ownPasskeyOptions', ENROLMENT_OPTIONS)
    answer('addOwnPasskey', { id: 'p2' })
    await ops.addPasskey(' Phone ', SESSION.id)
    expect(calls.map((it) => it.operation)).toEqual(['loginOptions', 'login', 'ownPasskeyOptions', 'addOwnPasskey'])
    expect(authenticator.asked.create[0]?.publicKey?.user.name).toBe('olga@ops.test')
    expect(calls[3]?.args[0]).toEqual({ attestationObject: 'Bw', clientDataJson: 'CA', label: 'Phone' })
  })

  test('a refused step-up creates nothing', async () => {
    const authenticator = fakeCredentials()
    const { ops, answer, calls } = opsWith(authenticator.credentials)
    answer('loginOptions', LOGIN_OPTIONS)
    answer('login', refused(422))
    await expect(ops.addPasskey('', SESSION.id)).rejects.toEqual(refused(422))
    expect(authenticator.asked.create).toEqual([])
    expect(calls.map((it) => it.operation)).toEqual(['loginOptions', 'login'])
  })

  test('a step-up that logged in another operator creates nothing', async () => {
    const authenticator = fakeCredentials()
    const { ops, answer, calls } = opsWith(authenticator.credentials)
    answer('loginOptions', LOGIN_OPTIONS)
    answer('login', { id: 'someone-else', displayName: 'Anton Approver' })
    await expect(ops.addPasskey('', SESSION.id)).rejects.toThrow(AnotherOperator)
    expect(authenticator.asked.create).toEqual([])
    expect(calls.map((it) => it.operation)).toEqual(['loginOptions', 'login'])
  })

  test('calls nothing in a browser without passkeys', async () => {
    const { ops, calls } = opsWith(null)
    await expect(ops.addPasskey('', SESSION.id)).rejects.toThrow(PasskeysUnsupported)
    expect(calls).toEqual([])
  })
})

describe('problems', () => {
  test.each([
    [new PasskeysUnsupported(), 'login', 'no passkeys'],
    [new AnotherOperator(), 'passkey', 'belongs to another operator'],
    [new DOMException('x', 'NotAllowedError'), 'login', 'not used'],
    [new TypeError('Failed to fetch'), 'login', 'cannot be reached'],
    [refused(422), 'login', 'does not log in'],
    [refused(422), 'enrol', 'no longer works'],
    [refused(401), 'enrol', 'session ended'],
    [new ApiError(500, null), 'login', 'went wrong'],
    [refused(422), 'passkey', 'your last one'],
    [refused(422), 'decide', 'author or its target'],
    [refused(422, 'operator_email_domain'), 'submit', 'corporate domains'],
    [refused(422, 'operator_email_domain'), 'decide', 'corporate domains'],
    [refused(422), 'submit', 'Check the fields'],
    [refused(422), 'tenant', 'not in a state'],
    [refused(422), 'load', 'refused this'],
    [refused(409), 'decide', 'changed this first'],
    [refused(409, 'outside_working_hours'), 'submit', 'only inside the working hours'],
    [refused(409, 'outside_working_hours'), 'decide', 'only inside the working hours'],
    [refused(409, 'approver_cap_reached'), 'submit', 'as many approvers as it allows'],
    [refused(409, 'approver_cap_reached'), 'decide', 'as many approvers as it allows'],
    [refused(409, 'approver_cooldown'), 'submit', 'joined too recently'],
    [refused(404), 'load', 'no longer exists'],
    [refused(400), 'submit', 'does not take a value'],
    [refused(403, 'reauthentication_required'), 'passkey', 'Log in with your passkey again'],
    [refused(403, 'approver_required'), 'decide', 'Only an approver approves'],
    [refused(403), 'decide', 'refused this action'],
    [new MissingReason(), 'veto', 'Give the reason'],
    [refused(409), 'veto', 'no longer scheduled'],
    [refused(409), 'veto-change', 'no longer scheduled'],
    [refused(422), 'veto', 'its reason must have 1 to 500 characters.'],
    [refused(422), 'veto-change', 'the operator a change is about cannot veto it'],
  ] as const)('%s on %s reads "%s"', (error, action, text) => {
    expect(problemOf(error, action)).toContain(text)
  })
})
