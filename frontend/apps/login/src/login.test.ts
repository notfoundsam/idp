import { afterEach, describe, expect, test, vi } from 'vitest'
import { browserNavigation, DIRECT_LOGIN_TARGET } from './login'
import { FLOW_ID, flowAt, loginWith, passkeyCredentials, refused } from './testing'

describe('starting', () => {
  test('a page opened by an SP reads the flow named in its URL', async () => {
    const { login, answer, calls } = loginWith({ search: `?flow=${FLOW_ID}` })
    answer('getFlow', flowAt('IDENTIFY'))
    await login.begin()
    expect(calls).toEqual([{ operation: 'getFlow', args: [FLOW_ID] }])
    expect(login.state.phase).toBe('step')
    expect(login.state.flow?.step).toBe('IDENTIFY')
  })

  test('a page opened directly starts a flow and keeps it in the URL, so a reload goes on with it', async () => {
    const { login, answer, navigation } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    await login.begin()
    expect(navigation.replaced).toBe(`/login/?flow=${FLOW_ID}`)
    expect(login.state.flow?.step).toBe('IDENTIFY')
  })

  test('the console asks for a fresh login, which ignores the session and returns to the console', async () => {
    const { login, answer, calls, navigation } = loginWith({ search: '?reauthenticate' })
    answer('startFlow', flowAt('IDENTIFY'))
    answer('submitLogin', flowAt('PASSWORD'))
    answer('submitPassword', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await login.begin()
    expect(calls).toEqual([{ operation: 'startFlow', args: [{ reauthenticate: true }] }])
    expect(navigation.replaced).toBe(`/login/?flow=${FLOW_ID}`)
    await login.submit((id) => login.client.submitLogin(id, 'alice@acme.test'))
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(navigation.assigned).toEqual([DIRECT_LOGIN_TARGET])
  })

  test('a login that the console asked for leads back to its page, also after a reload', async () => {
    const page = '/console/security#recovery-codes'
    const address = `/login/?${new URLSearchParams({ flow: FLOW_ID, return: page }).toString()}`
    const first = loginWith({ search: `?reauthenticate&return=${encodeURIComponent(page)}` })
    first.answer('startFlow', flowAt('IDENTIFY'))
    await first.login.begin()
    expect(first.navigation.replaced).toBe(address)
    expect(first.login.restartPath).toBe(`/login/?${new URLSearchParams({ return: page }).toString()}`)

    const reloaded = loginWith({ search: new URL(address, 'https://acme.idp.test').search })
    reloaded.answer('getFlow', flowAt('COMPLETE'))
    reloaded.answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await reloaded.login.begin()
    expect(reloaded.navigation.assigned).toEqual([page])
  })

  test('an SP that waits for the login goes before the page in the address', async () => {
    const { login, answer, navigation } = loginWith({ search: `?flow=${FLOW_ID}&return=%2Fconsole%2Fsecurity` })
    answer('getFlow', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: `/saml/resume/${FLOW_ID}`, offerPasskey: false, notices: [] })
    await login.begin()
    expect(navigation.assigned).toEqual([`/saml/resume/${FLOW_ID}`])
  })

  test('another site in the address is ignored', async () => {
    const { login, answer, navigation } = loginWith({ search: `?flow=${FLOW_ID}&return=https%3A%2F%2Fevil.test%2Fconsole%2F` })
    answer('getFlow', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await login.begin()
    expect(navigation.assigned).toEqual([DIRECT_LOGIN_TARGET])
    expect(login.restartPath).toBe('/login/')
  })

  test.each([
    ['https://acme.idp.test/login/?flow=1', 'assign'],
    ['https://acme.idp.test/console/security#recovery-codes', 'reload'],
  ])('from %s the browser loads the page with its section by: %s', (href, by) => {
    const location = { href, search: '', assign: vi.fn(), reload: vi.fn() }
    const history = { state: null, replaceState: vi.fn() }
    browserNavigation({ location, history } as unknown as Window).assign('/console/security#recovery-codes')
    expect(location.assign).toHaveBeenCalledTimes(by === 'assign' ? 1 : 0)
    expect(location.reload).toHaveBeenCalledTimes(by === 'reload' ? 1 : 0)
  })

  test('a page opened directly asks for no fresh login', async () => {
    const { login, answer, calls } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    await login.begin()
    expect(calls).toEqual([{ operation: 'startFlow', args: [] }])
  })

  test('a flow that a live session already completes goes on to the SP without a form', async () => {
    const { login, answer, navigation } = loginWith({ search: `?flow=${FLOW_ID}` })
    answer('getFlow', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: `/saml/resume/${FLOW_ID}`, offerPasskey: false, notices: [] })
    await login.begin()
    expect(navigation.assigned).toEqual([`/saml/resume/${FLOW_ID}`])
  })

  test('a flow that is gone reads as expired', async () => {
    const { login, answer } = loginWith({ search: `?flow=${FLOW_ID}` })
    answer('getFlow', refused(410))
    await login.begin()
    expect(login.state.phase).toBe('expired')
  })

  test('a server that cannot be reached fails the page instead of showing a form', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', new TypeError('Failed to fetch'))
    await login.begin()
    expect(login.state.phase).toBe('failed')
    expect(login.state.problem).toBe('unreachable')
  })
})

describe('steps', () => {
  test('each answer shows the step the server names next', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    answer('submitLogin', flowAt('PASSWORD'))
    answer('submitPassword', flowAt('SECOND_FACTOR', ['TOTP', 'RECOVERY_CODE']))
    await login.begin()
    await login.submit((id) => login.client.submitLogin(id, 'alice@acme.test'))
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(login.state.flow).toEqual(flowAt('SECOND_FACTOR', ['TOTP', 'RECOVERY_CODE']))
  })

  test('the last step completes the flow and leaves for where the SP waits', async () => {
    const { login, answer, navigation } = loginWith()
    answer('startFlow', flowAt('SECOND_FACTOR', ['TOTP']))
    answer('submitTotp', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: `/saml/resume/${FLOW_ID}`, offerPasskey: false, notices: [] })
    await login.begin()
    await login.submit((id) => login.client.submitTotp(id, '123456'))
    expect(navigation.assigned).toEqual([`/saml/resume/${FLOW_ID}`])
  })

  test('a login that came from no SP leaves for the console', async () => {
    const { login, answer, navigation } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await login.begin()
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(navigation.assigned).toEqual([DIRECT_LOGIN_TARGET])
  })

  test('a refused answer stays on the step and says so', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', refused(422))
    await login.begin()
    await login.submit((id) => login.client.submitPassword(id, 'wrong'))
    expect(login.state.flow?.step).toBe('PASSWORD')
    expect(login.state.problem).toBe('rejected')
  })

  test('the problem is cleared on the next step, not on a retry', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', refused(422), flowAt('SECOND_FACTOR', ['TOTP']))
    await login.begin()
    await login.submit((id) => login.client.submitPassword(id, 'wrong'))
    expect(login.state.problem).toBe('rejected')
    await login.submit((id) => login.client.submitPassword(id, 'right'))
    expect(login.state.problem).toBeNull()
  })

  test('a limit says how long to wait', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', refused(429, 42))
    await login.begin()
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(login.state.problem).toBe('throttled')
    expect(login.state.retryAfter).toBe(42)
  })

  test('a conflict reads the flow again and goes on from where it stands', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', refused(409))
    answer('getFlow', flowAt('SECOND_FACTOR', ['TOTP']))
    await login.begin()
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(login.state.flow?.step).toBe('SECOND_FACTOR')
    expect(login.state.problem).toBeNull()
  })

  test('a flow that expires on a step reads as expired', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', refused(410))
    await login.begin()
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(login.state.phase).toBe('expired')
    expect(login.state.flow).toBeNull()
  })

  test('a passkey the user cancels is a refusal on the step', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    await login.begin()
    await login.submit(async () => {
      throw new DOMException('cancelled', 'NotAllowedError')
    })
    expect(login.state.phase).toBe('step')
    expect(login.state.problem).toBe('rejected')
  })

  test('the answer to a challenge goes to the flow that asked for it, even when the page moved on meanwhile', async () => {
    const { login, answer, calls } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    answer('beginPasskeyLogin', { challenge: 'AAAA', rpId: 'acme.idp.test', userVerification: 'required' })
    answer('submitPasskey', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await login.begin()
    const device = passkeyCredentials()
    await login.submitPasskey({
      get: () => {
        login.state.flow = { ...flowAt('IDENTIFY'), id: 'another-flow' }
        return device.get()
      },
    } as unknown as CredentialsContainer)
    const flows = calls.filter((call) => call.operation.includes('Passkey')).map((call) => call.args[0])
    expect(flows).toEqual([FLOW_ID, FLOW_ID])
  })

  test('an enrollment shows the recovery codes before the next step', async () => {
    const { login, answer, navigation } = loginWith()
    answer('startFlow', flowAt('ENROLL_MFA', ['PASSKEY', 'TOTP']))
    answer('confirmTotpEnrollment', { ...flowAt('COMPLETE'), recoveryCodes: ['aaaa-bbbb', 'cccc-dddd'] })
    answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await login.begin()
    await login.enroll((id) => login.client.confirmTotpEnrollment(id, '123456'))
    expect(login.state.phase).toBe('recovery-codes')
    expect(login.state.recoveryCodes).toEqual(['aaaa-bbbb', 'cccc-dddd'])
    expect(navigation.assigned).toEqual([])
    await login.codesSaved()
    expect(login.state.recoveryCodes).toEqual([])
    expect(navigation.assigned).toEqual([DIRECT_LOGIN_TARGET])
  })
})

describe('invitations', () => {
  test('the first password goes with the token on a flow that ignores a live session', async () => {
    const { login, answer, calls } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    answer('acceptInvitation', flowAt('ENROLL_MFA', ['TOTP']))
    login.beginInvitation('mail-token')
    expect(login.state.phase).toBe('invitation')
    await login.acceptInvitation('first password')
    expect(calls).toEqual([
      { operation: 'startFlow', args: [{ reauthenticate: true }] },
      { operation: 'acceptInvitation', args: [FLOW_ID, 'mail-token', 'first password'] },
    ])
    expect(login.state.phase).toBe('step')
    expect(login.state.flow?.step).toBe('ENROLL_MFA')
  })

  test('once the password is set the flow is in the URL, so a reload goes on with the next step', async () => {
    const { login, answer, navigation } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    answer('acceptInvitation', flowAt('ENROLL_MFA', ['TOTP']))
    login.beginInvitation('mail-token')
    expect(navigation.replaced).toBeNull()
    await login.acceptInvitation('first password')
    expect(navigation.replaced).toBe(`/login/?flow=${FLOW_ID}`)
  })

  test('a refused password keeps the form and tries again on the same flow', async () => {
    const { login, answer, calls } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    answer('acceptInvitation', refused(422), flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    login.beginInvitation('mail-token')
    await login.acceptInvitation('weak')
    expect(login.state.phase).toBe('invitation')
    expect(login.state.problem).toBe('rejected')
    await login.acceptInvitation('a much better password')
    expect(calls.filter((it) => it.operation === 'startFlow')).toHaveLength(1)
  })

  test('a flow that expired while the form was open is replaced on the next try', async () => {
    const { login, answer, calls } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'), flowAt('IDENTIFY'))
    answer('acceptInvitation', refused(410), flowAt('ENROLL_MFA', ['TOTP']))
    login.beginInvitation('mail-token')
    await login.acceptInvitation('first password')
    expect(login.state.phase).toBe('invitation')
    expect(login.state.problem).toBe('unexpected')
    await login.acceptInvitation('first password')
    expect(calls.filter((it) => it.operation === 'startFlow')).toHaveLength(2)
    expect(login.state.flow?.step).toBe('ENROLL_MFA')
  })

  test('a link without a token fails the page before any call', () => {
    const { login, calls } = loginWith()
    login.beginInvitation(null)
    expect(login.state.phase).toBe('failed')
    expect(login.state.problem).toBe('broken-link')
    expect(calls).toEqual([])
  })
})

describe('releases', () => {
  test('a step the page does not know reloads it, so the bundle of the new release draws it', async () => {
    const { login, answer, reloads } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    answer('submitLogin', flowAt('CONFIRM_DEVICE'))
    await login.begin()
    await login.submit((id) => login.client.submitLogin(id, 'alice@acme.test'))
    expect(reloads.count).toBe(1)
  })

  test('an unknown step after a refused reload fails the page', async () => {
    const { login, answer } = loginWith({ reloads: false })
    answer('startFlow', flowAt('CONFIRM_DEVICE'))
    await login.begin()
    expect(login.state.phase).toBe('failed')
  })

  test('a new release reloads on the next step, not on the form being filled in', async () => {
    const { login, answer, release, reloads } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', refused(422), flowAt('SECOND_FACTOR', ['TOTP']))
    await login.begin()
    release.observe('1.1.0')
    await login.submit((id) => login.client.submitPassword(id, 'wrong'))
    expect(reloads.count).toBe(0)
    await login.submit((id) => login.client.submitPassword(id, 'right'))
    expect(reloads.count).toBe(1)
  })

  test('the same release never reloads', async () => {
    const { login, answer, release, reloads } = loginWith()
    answer('startFlow', flowAt('IDENTIFY'))
    answer('submitLogin', flowAt('PASSWORD'))
    await login.begin()
    release.observe('1.0.0')
    await login.submit((id) => login.client.submitLogin(id, 'alice@acme.test'))
    expect(reloads.count).toBe(0)
  })

  test('a new release does not hold up leaving for the SP', async () => {
    const { login, answer, release, reloads, navigation } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: `/saml/resume/${FLOW_ID}`, offerPasskey: false, notices: [] })
    await login.begin()
    release.observe('1.1.0')
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(reloads.count).toBe(0)
    expect(navigation.assigned).toHaveLength(1)
  })

  test('426 keeps the step on screen and asks for a reload', async () => {
    const { login, answer } = loginWith()
    answer('startFlow', flowAt('PASSWORD'))
    answer('submitPassword', refused(426))
    await login.begin()
    await login.submit((id) => login.client.submitPassword(id, 'secret'))
    expect(login.state.phase).toBe('step')
    expect(login.state.problem).toBe('outdated')
  })
})

describe('notices of what changed', () => {
  const RESUME = `/saml/resume/${FLOW_ID}`
  const NOTICES = [
    { id: 'n2', kind: 'PASSWORD_RESET', occurredAt: '2027-01-04T09:30:00Z' },
    { id: 'n1', kind: 'TOTP_ADDED', occurredAt: '2027-01-02T08:00:00Z' },
  ]

  async function noticed({ offerPasskey = false, returnUrl = RESUME as string | null, search = '' } = {}) {
    const setup = loginWith({ canKeepPasskey: true, search })
    setup.answer('startFlow', flowAt('PASSWORD'))
    setup.answer('submitPassword', flowAt('SECOND_FACTOR', ['TOTP']))
    setup.answer('submitTotp', flowAt('COMPLETE'))
    setup.answer('completeFlow', { returnUrl, offerPasskey, notices: NOTICES })
    await setup.login.begin()
    await setup.login.submit((id) => setup.login.client.submitPassword(id, 'secret'))
    await setup.login.submit((id) => setup.login.client.submitTotp(id, '123456'))
    return setup
  }

  afterEach(() => vi.useRealTimers())

  test('are shown once the session is open, and a reload would go on to the SP', async () => {
    const { login, navigation, account } = await noticed()
    expect(login.state.phase).toBe('notices')
    expect(login.state.notices).toEqual(NOTICES)
    expect(login.state.busy).toBe(false)
    expect(navigation.replaced).toBe(RESUME)
    expect(navigation.assigned).toEqual([])
    expect(account.confirmed).toEqual([])
  })

  test('are confirmed by their ids, and the login goes on to the SP, or to the page the console asked for', async () => {
    const { login, navigation, account } = await noticed()
    await login.confirmNotices()
    expect(account.confirmed).toEqual([['n2', 'n1']])
    expect(navigation.assigned).toEqual([RESUME])

    const back = await noticed({ returnUrl: null, search: '?return=%2Fconsole%2Fsecurity%23passkeys' })
    await back.login.confirmNotices()
    expect(back.navigation.assigned).toEqual(['/console/security#passkeys'])
  })

  test('come before the offer of a passkey, whichever way the user answers', async () => {
    const confirming = await noticed({ offerPasskey: true })
    expect(confirming.login.state.phase).toBe('notices')
    await confirming.login.confirmNotices()
    expect(confirming.login.state.phase).toBe('passkey-offer')
    expect(confirming.navigation.assigned).toEqual([])
    confirming.login.declinePasskey()
    expect(confirming.navigation.assigned).toEqual([RESUME])

    const passing = await noticed({ offerPasskey: true })
    passing.login.passNotices()
    expect(passing.login.state.phase).toBe('passkey-offer')
  })

  test('are left alone by somebody who goes on without confirming', async () => {
    const { login, navigation, account } = await noticed()
    login.passNotices()
    expect(account.confirmed).toEqual([])
    expect(navigation.assigned).toEqual([RESUME])
  })

  test.each([
    ['an old login', refused(403, null, 'reauthentication_required')],
    ['a session that ended', refused(401)],
    ['an error of the server', refused(500)],
    ['no network', new TypeError('Failed to fetch')],
  ])('that cannot be confirmed for %s keep nobody from the service', async (_, failure) => {
    const { login, navigation, account } = await noticed()
    account.answer = () => Promise.reject(failure)
    await login.confirmNotices()
    expect(login.state.problem).toBeNull()
    expect(login.state.busy).toBe(false)
    expect(navigation.assigned).toEqual([RESUME])
  })

  test('wait five seconds for the confirmation at most, and a second press sends none', async () => {
    const { login, navigation, account } = await noticed()
    vi.useFakeTimers()
    account.answer = () => new Promise(() => {})
    const confirming = login.confirmNotices()
    await login.confirmNotices()
    expect(account.confirmed).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(4_999)
    expect(login.state.busy).toBe(true)
    expect(navigation.assigned).toEqual([])
    await vi.advanceTimersByTimeAsync(1)
    await confirming
    expect(navigation.assigned).toEqual([RESUME])
  })
})

describe('a passkey for this device', () => {
  const OPTIONS = { challenge: 'AAAA', rpId: 'acme.idp.test', userVerification: 'required' }
  const RESUME = `/saml/resume/${FLOW_ID}`

  /** Up to the second factor, past a password typed on this page. */
  async function atSecondFactor({ canKeepPasskey = true, offerPasskey = true } = {}) {
    const setup = loginWith({ canKeepPasskey })
    setup.answer('startFlow', flowAt('PASSWORD'))
    setup.answer('submitPassword', flowAt('SECOND_FACTOR', ['PASSKEY', 'TOTP', 'RECOVERY_CODE']))
    setup.answer('completeFlow', { returnUrl: RESUME, offerPasskey, notices: [] })
    setup.answer('beginPasskeyLogin', OPTIONS)
    await setup.login.begin()
    await setup.login.submit((id) => setup.login.client.submitPassword(id, 'secret'))
    return setup
  }

  async function offeredAfterCode() {
    const setup = await atSecondFactor()
    setup.answer('submitRecoveryCode', flowAt('COMPLETE'))
    await setup.login.submit((id) => setup.login.client.submitRecoveryCode(id, 'aaaa-bbbb'))
    return setup
  }

  test('is offered after a password and a code, once the session is open, and a reload would go on to the SP', async () => {
    const { login, navigation, calls } = await offeredAfterCode()
    expect(calls.at(-1)).toEqual({ operation: 'completeFlow', args: [FLOW_ID, { mayOfferPasskey: true }] })
    expect(login.state.phase).toBe('passkey-offer')
    expect(navigation.replaced).toBe(RESUME)
    expect(navigation.assigned).toEqual([])
  })

  test('is offered after a passkey of a phone, on the first step and after the password', async () => {
    const first = loginWith({ canKeepPasskey: true })
    first.answer('startFlow', flowAt('IDENTIFY'))
    first.answer('beginPasskeyLogin', OPTIONS)
    first.answer('submitPasskey', flowAt('COMPLETE'))
    first.answer('completeFlow', { returnUrl: null, offerPasskey: true, notices: [] })
    await first.login.begin()
    await first.login.submitPasskey(passkeyCredentials('cross-platform'))
    expect(first.login.state.phase).toBe('passkey-offer')

    const second = await atSecondFactor()
    second.answer('submitPasskey', flowAt('COMPLETE'))
    await second.login.submitPasskey(passkeyCredentials('cross-platform'))
    expect(second.login.state.phase).toBe('passkey-offer')
  })

  test('is not offered after a passkey of this device', async () => {
    const { login, answer, navigation, offer, calls } = await atSecondFactor({ offerPasskey: false })
    answer('submitPasskey', flowAt('COMPLETE'))
    await login.submitPasskey(passkeyCredentials('platform'))
    expect(navigation.assigned).toEqual([RESUME])
    expect(offer.calls).toEqual([])
    expect(calls.at(-1)?.args).toEqual([FLOW_ID, { mayOfferPasskey: false }])
  })

  test('a passkey that was refused does not count, the code after it does', async () => {
    const { login, answer } = await atSecondFactor()
    answer('submitPasskey', refused(422))
    answer('submitTotp', flowAt('COMPLETE'))
    await login.submitPasskey(passkeyCredentials('platform'))
    expect(login.state.problem).toBe('rejected')
    await login.submit((id) => login.client.submitTotp(id, '123456'))
    expect(login.state.phase).toBe('passkey-offer')
  })

  test('is not offered when only the second factor was proved here: the session may be too old to add one', async () => {
    const { login, answer, navigation, offer } = loginWith({ canKeepPasskey: true })
    answer('startFlow', flowAt('SECOND_FACTOR', ['TOTP']))
    answer('submitTotp', flowAt('COMPLETE'))
    answer('completeFlow', { returnUrl: RESUME, offerPasskey: false, notices: [] })
    await login.begin()
    await login.submit((id) => login.client.submitTotp(id, '123456'))
    expect(navigation.assigned).toEqual([RESUME])
    expect(offer.calls).toEqual([])
  })

  test('is not offered after a password alone, nor right after a factor was set up', async () => {
    const alone = loginWith({ canKeepPasskey: true })
    alone.answer('startFlow', flowAt('PASSWORD'))
    alone.answer('submitPassword', flowAt('COMPLETE'))
    alone.answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await alone.login.begin()
    await alone.login.submit((id) => alone.login.client.submitPassword(id, 'secret'))
    expect(alone.navigation.assigned).toEqual([DIRECT_LOGIN_TARGET])

    const enrolled = loginWith({ canKeepPasskey: true })
    enrolled.answer('startFlow', flowAt('PASSWORD'))
    enrolled.answer('submitPassword', flowAt('ENROLL_MFA', ['TOTP']))
    enrolled.answer('confirmTotpEnrollment', { ...flowAt('COMPLETE'), recoveryCodes: ['aaaa-bbbb'] })
    enrolled.answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    await enrolled.login.begin()
    await enrolled.login.submit((id) => enrolled.login.client.submitPassword(id, 'secret'))
    await enrolled.login.enroll((id) => enrolled.login.client.confirmTotpEnrollment(id, '123456'))
    await enrolled.login.codesSaved()
    expect(enrolled.navigation.assigned).toEqual([DIRECT_LOGIN_TARGET])
    expect([...alone.offer.calls, ...enrolled.offer.calls]).toEqual([])
  })

  test.each([
    ['a device that cannot keep one', { canKeepPasskey: false, offerPasskey: false }],
    ['a browser that the server says was asked enough', { canKeepPasskey: true, offerPasskey: false }],
  ])('%s goes straight on', async (_, given) => {
    const { login, answer, navigation, calls } = await atSecondFactor(given)
    answer('submitTotp', flowAt('COMPLETE'))
    await login.submit((id) => login.client.submitTotp(id, '123456'))
    expect(calls.at(-1)?.args).toEqual([FLOW_ID, { mayOfferPasskey: given.canKeepPasskey }])
    expect(navigation.assigned).toEqual([RESUME])
    expect(navigation.replaced).toBe(`/login/?flow=${FLOW_ID}`)
  })

  test('an added passkey goes on to the SP', async () => {
    const { login, navigation } = await offeredAfterCode()
    await login.acceptPasskey()
    expect(navigation.assigned).toEqual([RESUME])
  })

  test('recovery codes that came with it are shown before that', async () => {
    const { login, navigation, offer } = await offeredAfterCode()
    offer.accepted = ['cccc-dddd']
    await login.acceptPasskey()
    expect(login.state.phase).toBe('recovery-codes')
    expect(login.state.recoveryCodes).toEqual(['cccc-dddd'])
    expect(navigation.assigned).toEqual([])
    await login.codesSaved()
    expect(navigation.assigned).toEqual([RESUME])
  })

  test('declining goes on', async () => {
    const { login, navigation } = await offeredAfterCode()
    login.declinePasskey()
    expect(navigation.assigned).toEqual([RESUME])
  })

  test('a passkey the browser did not make keeps the offer on screen', async () => {
    const { login, navigation, offer } = await offeredAfterCode()
    offer.accepted = new DOMException('Cancelled', 'NotAllowedError')
    await login.acceptPasskey()
    expect(login.state.phase).toBe('passkey-offer')
    expect(login.state.problem).toBe('rejected')
    expect(login.state.busy).toBe(false)
    expect(navigation.assigned).toEqual([])
  })

  test('a session that may not add one goes on instead of failing the login', async () => {
    const { login, navigation, offer } = await offeredAfterCode()
    offer.accepted = refused(403, null, 'reauthentication_required')
    await login.acceptPasskey()
    expect(navigation.assigned).toEqual([RESUME])
  })
})
