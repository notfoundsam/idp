import { qrModules, UI_TEXTS, uiEn, type Locale } from '@idp/ui'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import App from './App.vue'
import { LOGIN_TEXTS, loginEn, type LoginTexts } from './i18n'
import type { Page } from './pages'
import { FLOW_ID, flowAt, loginWith, passkeyCredentials, refused, testI18n } from './testing'

async function mounted(
  setup: ReturnType<typeof loginWith>,
  credentials: CredentialsContainer | null = null,
  page: Page = 'login',
  token: string | null = null,
  i18n = testI18n(),
  username: string | null = null,
) {
  const reloadPage = vi.fn()
  const wrapper = mount(App, {
    props: { login: setup.login, release: setup.release, credentials, host: 'acme.idp.test', reloadPage, page, token, username },
    global: { plugins: [i18n] },
  })
  await settled()
  return { wrapper, reloadPage }
}

const onPage = (setup: ReturnType<typeof loginWith>, page: Page, token: string | null = null) => mounted(setup, null, page, token)

const APPLICATION = '3f1c9a52-6b0d-4e8a-9c47-1d2e5f8a7b36'
const REFUSED = `?application=${APPLICATION}&reference=K7QM-3XRD&at=1800000000`
const EXPENSES = { application: 'Expenses', applicationUrl: 'https://expenses.idp.test/', login: 'grace@acme.test' }

async function submitted(wrapper: Awaited<ReturnType<typeof mounted>>['wrapper']) {
  await wrapper.get('form').trigger('submit')
  await settled()
}

async function settled() {
  await flushPromises()
  await vi.dynamicImportSettled()
  await flushPromises()
}

describe('steps on screen', () => {
  test('the first step asks for the login and sends it', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('submitLogin', flowAt('PASSWORD'))
    const { wrapper } = await mounted(setup)
    await wrapper.get('#login').setValue('  alice@acme.test ')
    await wrapper.get('form').trigger('submit')
    await settled()
    expect(setup.calls.at(-1)).toEqual({ operation: 'submitLogin', args: [setup.login.state.flow?.id, 'alice@acme.test'] })
    expect(wrapper.find('[data-step="PASSWORD"]').exists()).toBe(true)
  })

  test('the password field hides what is typed and suits a password manager', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    const { wrapper } = await mounted(setup)
    const field = wrapper.get('#password')
    expect(field.attributes('type')).toBe('password')
    expect(field.attributes('autocomplete')).toBe('current-password')
  })

  test('a passkey is offered on the first step only where the browser has passkeys', async () => {
    const without = loginWith()
    without.answer('startFlow', flowAt('IDENTIFY'))
    expect((await mounted(without)).wrapper.text()).not.toContain('Sign in with a passkey')
    const withPasskeys = loginWith()
    withPasskeys.answer('startFlow', flowAt('IDENTIFY'))
    expect((await mounted(withPasskeys, {} as CredentialsContainer)).wrapper.text()).toContain('Sign in with a passkey')
  })

  test('the second factor offers the factors of the step and switches between them', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('SECOND_FACTOR', ['TOTP', 'RECOVERY_CODE']))
    setup.answer('submitRecoveryCode', refused(422))
    const { wrapper } = await mounted(setup)
    expect(wrapper.get('#totp').attributes('autocomplete')).toBe('one-time-code')
    await wrapper.get('button[type="button"]').trigger('click')
    await wrapper.get('#recovery-code').setValue('abcd-efgh')
    await wrapper.get('form').trigger('submit')
    await settled()
    expect(setup.calls.at(-1)?.operation).toBe('submitRecoveryCode')
    expect(wrapper.get('[role="alert"]').text()).toContain('did not work')
  })

  test('a passkey that the browser cannot use is not offered as a second factor', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('SECOND_FACTOR', ['PASSKEY', 'TOTP']))
    const { wrapper } = await mounted(setup)
    expect(wrapper.find('#totp').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('passkey')
  })

  test('a passkey as the second factor says how to use one on a phone, and names the other ways only where there are any', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('SECOND_FACTOR', ['PASSKEY', 'RECOVERY_CODE']))
    const { wrapper } = await mounted(setup, {} as CredentialsContainer)
    expect(wrapper.text()).toContain(loginEn['secondFactor.passkeyOnPhone'])
    expect(wrapper.text()).toContain(loginEn['secondFactor.passkeyOutOfReach'])
    expect(wrapper.get('a[href="/add-device"]').text()).toBe(loginEn['secondFactor.addThisDevice'])
    const only = loginWith()
    only.answer('startFlow', flowAt('SECOND_FACTOR', ['PASSKEY']))
    const { wrapper: alone } = await mounted(only, {} as CredentialsContainer)
    expect(alone.text()).toContain(loginEn['secondFactor.passkeyOnPhone'])
    expect(alone.text()).not.toContain(loginEn['secondFactor.passkeyOutOfReach'])
  })

  test('a login with a code ends with the offer of a passkey, which can be declined', async () => {
    const setup = loginWith({ canKeepPasskey: true })
    setup.answer('startFlow', flowAt('PASSWORD'))
    setup.answer('submitPassword', flowAt('SECOND_FACTOR', ['TOTP']))
    setup.answer('submitTotp', flowAt('COMPLETE'))
    setup.answer('completeFlow', { returnUrl: null, offerPasskey: true, notices: [] })
    const { wrapper } = await mounted(setup)
    await wrapper.get('#password').setValue('secret')
    await submitted(wrapper)
    await wrapper.get('#totp').setValue('123456')
    await submitted(wrapper)
    expect(wrapper.get('h1').text()).toBe(loginEn['title.passkeyOffer'])
    expect(wrapper.text()).toContain(loginEn['offer.later'])
    expect(wrapper.findAll('.button--primary')).toHaveLength(1)
    setup.offer.accepted = new DOMException('Cancelled', 'NotAllowedError')
    await wrapper.get('.button--primary').trigger('click')
    await settled()
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn['offer.notCreated'])
    await wrapper.findAll('button').find((it) => it.text() === loginEn['offer.decline'])?.trigger('click')
    expect(setup.navigation.assigned).toEqual(['/console/'])
  })

  const EVERY_NOTICE = ['PASSKEY_ADDED', 'TOTP_ADDED', 'PASSWORD_RESET', 'MFA_RESET', 'EMAIL_ADDED']
  const steps = (wrapper: VueWrapper) => wrapper.findAll('ol li').map((it) => it.text())

  /** A login that ends with notices of [kinds] on screen, in the language of the page. */
  async function noticed(languages = ['en-US'], { kinds = EVERY_NOTICE, returnUrl = null as string | null } = {}) {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('submitLogin', flowAt('PASSWORD'))
    setup.answer('submitPassword', flowAt('COMPLETE'))
    const notices = kinds.map((kind, index) => ({ id: `n${index}`, kind, occurredAt: `2027-01-0${index + 1}T09:30:00Z` }))
    setup.answer('completeFlow', { returnUrl, offerPasskey: false, notices })
    const { wrapper } = await mounted(setup, null, 'login', null, testI18n(languages))
    document.body.append(wrapper.element)
    await wrapper.get('#login').setValue('0042')
    await submitted(wrapper)
    await wrapper.get('#password').setValue('secret')
    await submitted(wrapper)
    const press = async (text: string) => {
      await wrapper.findAll('button').find((it) => it.text() === text)?.trigger('click')
      await settled()
    }
    return { ...setup, wrapper, press }
  }

  test('a login ends with what changed and when, and goes on once the user knows of it', async () => {
    const { wrapper, press, account, navigation } = await noticed()
    expect(wrapper.get('h1').text()).toBe(loginEn['title.notices'])
    expect(document.title).toBe(loginEn['title.notices'])
    expect(wrapper.get('[data-testid="flow-login"]').text()).toBe('0042')
    expect(document.activeElement).toBe(wrapper.get('[data-step="NOTICES"]').element)
    const rows = wrapper.findAll('[data-testid="notices"] li')
    expect(rows.map((it) => it.get('span').text())).toEqual([
      loginEn['notices.passkeyAdded'],
      loginEn['notices.totpAdded'],
      loginEn['notices.passwordReset'],
      loginEn['notices.mfaReset'],
      loginEn['notices.emailAdded'],
    ])
    const shown = new Intl.DateTimeFormat('en', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date('2027-01-01T09:30:00Z'))
    expect(rows[0]?.get('time').text()).toBe(shown)
    expect(rows[0]?.get('time').attributes('datetime')).toBe('2027-01-01T09:30:00Z')
    expect(wrapper.findAll('.button--primary')).toHaveLength(1)
    await press(loginEn['notices.confirm'])
    expect(account.confirmed).toEqual([['n0', 'n1', 'n2', 'n3', 'n4']])
    expect(navigation.assigned).toEqual(['/console/'])
    wrapper.unmount()
  })

  test('a user who knows nothing of a change is told what to do, in the language of the page, and nothing is confirmed', async () => {
    const ru = LOGIN_TEXTS.ru
    const { wrapper, press, account, navigation } = await noticed(['ru'])
    await press(ru['notices.disown'])
    const advice = wrapper.get('h2')
    expect(advice.text()).toBe(ru['notices.adviceTitle'])
    expect(document.activeElement).toBe(advice.element)
    expect(steps(wrapper)).toEqual([ru['notices.adviceEmail'], ru['notices.advicePassword'], ru['notices.adviceFactors'], ru['notices.adviceAdmin']])
    expect(wrapper.find('[data-testid="notices-late"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="notices"]').exists()).toBe(true)
    const link = wrapper.get('.button--primary')
    expect(link.text()).toBe(ru['notices.openMethods'])
    expect(link.attributes()).toMatchObject({ href: '/console/security', target: '_blank', rel: 'noopener' })
    expect(navigation.assigned).toEqual([])
    await press(ru['notices.goOn'])
    expect(account.confirmed).toEqual([])
    expect(navigation.assigned).toEqual(['/console/'])
    wrapper.unmount()
  })

  test('the advice speaks of an email only when one was added', async () => {
    const { wrapper, press } = await noticed(['en-US'], { kinds: ['PASSKEY_ADDED'] })
    await press(loginEn['notices.disown'])
    expect(steps(wrapper)).toEqual([loginEn['notices.advicePassword'], loginEn['notices.adviceFactors'], loginEn['notices.adviceAdmin']])
    wrapper.unmount()
  })

  test('somebody on the way to a service reads beside the advice that it does not wait for long', async () => {
    const { wrapper, press, navigation } = await noticed(['en-US'], { returnUrl: '/saml/resume/1' })
    const late = () => wrapper.find('[data-testid="notices-late"]')
    expect(late().exists()).toBe(false)
    await press(loginEn['notices.disown'])
    expect(late().text()).toBe(loginEn['notices.late'])
    await press(loginEn['notices.goOn'])
    expect(navigation.assigned).toEqual(['/saml/resume/1'])
    wrapper.unmount()
  })

  test('somebody who pressed the wrong answer still confirms, and waits with every button held', async () => {
    const { wrapper, press, account } = await noticed()
    account.answer = () => new Promise(() => {})
    await press(loginEn['notices.disown'])
    await press(loginEn['notices.confirm'])
    expect(account.confirmed).toHaveLength(1)
    expect(wrapper.findAll('button').every((it) => it.attributes('disabled') !== undefined)).toBe(true)
    wrapper.unmount()
  })

  test('a browser without passkeys, where only a passkey will do, is told what to do instead of being shown nothing', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('ENROLL_MFA', ['PASSKEY']))
    const { wrapper } = await mounted(setup)
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn['enroll.passkeyImpossible'])
    expect(wrapper.text()).not.toContain(loginEn['enroll.intro'])
    expect(wrapper.find('[data-step="ENROLL_MFA"] button').exists()).toBe(false)
  })

  test('setting up an app shows its key as a QR code, as text and as a link to open it with', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('ENROLL_MFA', ['TOTP']))
    setup.answer('beginTotpEnrollment', { secret: 'JBSWY3DPEHPK3PXP' })
    const { wrapper } = await mounted(setup)
    await wrapper.get('button').trigger('click')
    await settled()
    expect(wrapper.get('[data-testid="totp-secret"]').text()).toBe('JBSW Y3DP EHPK 3PXP')
    const link = wrapper.get('a').attributes('href') ?? ''
    expect(link).toMatch(/^otpauth:\/\/totp\/acme\.idp\.test\?secret=JBSWY3DPEHPK3PXP&/)
    expect(wrapper.get('[data-testid="qr-code"] path').attributes('d')).toBe(qrModules(link).path)
  })

  test('recovery codes are shown once and the page goes on when they are saved', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('ENROLL_MFA', ['TOTP']))
    setup.answer('beginTotpEnrollment', { secret: 'JBSWY3DPEHPK3PXP' })
    setup.answer('confirmTotpEnrollment', { ...flowAt('COMPLETE'), recoveryCodes: ['aaaa-bbbb'] })
    setup.answer('completeFlow', { returnUrl: null, offerPasskey: false, notices: [] })
    const { wrapper } = await mounted(setup)
    await wrapper.get('button').trigger('click')
    await settled()
    await wrapper.get('#totp').setValue('123456')
    await wrapper.get('form').trigger('submit')
    await settled()
    expect(wrapper.get('[data-testid="recovery-codes"]').text()).toBe('aaaa-bbbb')
    await wrapper.get('.button--primary').trigger('click')
    await settled()
    expect(setup.navigation.assigned).toEqual(['/console/'])
  })

  test('an expired flow offers to start again', async () => {
    const setup = loginWith({ search: '?flow=3f0c2b4e-8a51-4c8e-b8a4-5d0f9e7b1a20' })
    setup.answer('getFlow', refused(410))
    const { wrapper } = await mounted(setup)
    expect(wrapper.get('a').attributes('href')).toBe('/login/')
  })
})

describe('pages of mail links', () => {
  test('an invitation asks for a password under the rules of the policy and recommends 15 characters', async () => {
    const { wrapper } = await onPage(loginWith(), 'invite', 'mail-token')
    expect(wrapper.get('h1').text()).toBe('Accept your invitation')
    const field = wrapper.get('#new-password')
    expect(field.attributes('type')).toBe('password')
    expect(field.attributes('autocomplete')).toBe('new-password')
    expect(field.attributes('minlength')).toBe('8')
    expect(wrapper.get('#new-password-hint').text()).toContain('15 or more is recommended')
  })

  test('an accepted invitation goes on to the step the policy asks for', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('acceptInvitation', flowAt('ENROLL_MFA', ['TOTP']))
    const { wrapper } = await onPage(setup, 'invite', 'mail-token')
    await wrapper.get('#new-password').setValue('first password of mine')
    await submitted(wrapper)
    expect(setup.calls.at(-1)).toEqual({ operation: 'acceptInvitation', args: [FLOW_ID, 'mail-token', 'first password of mine'] })
    expect(wrapper.find('[data-step="ENROLL_MFA"]').exists()).toBe(true)
  })

  test('a refused invitation names both causes, because the answer does not tell them apart', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('acceptInvitation', refused(422))
    const { wrapper } = await onPage(setup, 'invite', 'mail-token')
    await wrapper.get('#new-password').setValue('password')
    await submitted(wrapper)
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn['problem.invitationRefused'])
    expect(wrapper.get('[role="alert"]').text()).toContain('ask your administrator')
    expect(wrapper.find('#new-password').exists()).toBe(true)
  })

  test('an invitation link without its token says so and calls nothing', async () => {
    const setup = loginWith()
    const { wrapper } = await onPage(setup, 'invite')
    expect(wrapper.get('[role="alert"]').text()).toContain('link is incomplete')
    expect(setup.calls).toEqual([])
  })

  test('a reset link sets the new password with its token and sends the user to sign in', async () => {
    const setup = loginWith()
    setup.answer('confirmPasswordReset', null)
    const { wrapper } = await onPage(setup, 'reset-password', 'mail-token')
    expect(wrapper.get('#new-password-hint').text()).toContain('15 or more')
    await wrapper.get('#new-password').setValue('a new password of mine')
    await submitted(wrapper)
    expect(setup.calls).toEqual([{ operation: 'confirmPasswordReset', args: ['mail-token', 'a new password of mine'] }])
    expect(wrapper.get('[data-testid="password-changed"]').text()).toContain('signed out')
    expect(wrapper.get('a').attributes('href')).toBe('/login/')
  })

  test('a refused reset keeps the form and offers a new link', async () => {
    const setup = loginWith()
    setup.answer('confirmPasswordReset', refused(422))
    const { wrapper } = await onPage(setup, 'reset-password', 'mail-token')
    await wrapper.get('#new-password').setValue('password')
    await submitted(wrapper)
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn['problem.passwordLinkRefused'])
    expect((wrapper.get('#new-password').element as HTMLInputElement).value).toBe('password')
    expect(wrapper.get('a').attributes('href')).toBe('/login/forgot-password')
  })

  test('a reset link without its token shows no form', async () => {
    const { wrapper } = await onPage(loginWith(), 'reset-password')
    expect(wrapper.find('form').exists()).toBe(false)
    expect(wrapper.get('[role="alert"]').text()).toContain('link is incomplete')
  })

  test('a new address is confirmed only when the user asks, not when the link opens', async () => {
    const setup = loginWith()
    setup.answer('confirmEmailChange', null)
    const { wrapper } = await onPage(setup, 'confirm-email', 'mail-token')
    expect(setup.calls).toEqual([])
    await submitted(wrapper)
    expect(setup.calls).toEqual([{ operation: 'confirmEmailChange', args: ['mail-token'] }])
    expect(wrapper.find('[data-testid="email-changed"]').exists()).toBe(true)
  })

  test('a spent confirmation link says so', async () => {
    const setup = loginWith()
    setup.answer('confirmEmailChange', refused(422))
    const { wrapper } = await onPage(setup, 'confirm-email', 'mail-token')
    await submitted(wrapper)
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn['problem.linkRefused'])
  })
})

describe('the username of a link', () => {
  const linked = (setup: ReturnType<typeof loginWith>, page: Page, username: string | null) =>
    mounted(setup, null, page, 'qr-token', testI18n(), username)

  test.each<Page>(['invite', 'reset-password'])('stands on the page %s where a password manager reads it, and cannot be changed', async (page) => {
    const { wrapper } = await linked(loginWith(), page, '0042')
    const field = wrapper.get<HTMLInputElement>('form input[name="username"]')
    expect(wrapper.get('label[for="username"]').text()).toBe('Username')
    expect(field.element.value).toBe('0042')
    expect(field.attributes('autocomplete')).toBe('username')
    expect(field.attributes('readonly')).toBeDefined()
    expect(field.attributes('hidden')).toBeUndefined()
    expect(field.element.compareDocumentPosition(wrapper.get('#new-password').element)).toBe(Node.DOCUMENT_POSITION_FOLLOWING)
  })

  test.each<Page>(['invite', 'reset-password'])('leaves no field on the page %s when the link has none', async (page) => {
    const { wrapper } = await linked(loginWith(), page, null)
    expect(wrapper.find('input[name="username"]').exists()).toBe(false)
    expect(wrapper.find('#new-password').exists()).toBe(true)
  })

  test('goes to no server, and names nobody on the steps after it', async () => {
    const invited = loginWith()
    invited.answer('startFlow', flowAt('IDENTIFY'))
    invited.answer('acceptInvitation', flowAt('ENROLL_MFA', ['TOTP']))
    const invitation = await linked(invited, 'invite', '0042')
    await invitation.wrapper.get('#new-password').setValue('first password of mine')
    await submitted(invitation.wrapper)
    expect(invitation.wrapper.find('[data-step="ENROLL_MFA"]').exists()).toBe(true)
    expect(invitation.wrapper.text()).not.toContain('0042')

    const forgotten = loginWith()
    forgotten.answer('confirmPasswordReset', null)
    const reset = await linked(forgotten, 'reset-password', '0042')
    await reset.wrapper.get('#new-password').setValue('a new password of mine')
    await submitted(reset.wrapper)
    expect(JSON.stringify([...invited.calls, ...forgotten.calls])).not.toContain('0042')
  })
})

describe('forgotten passwords', () => {
  test('the password step leads to the reset form', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    const { wrapper } = await mounted(setup)
    expect(wrapper.get('a').attributes('href')).toBe('/login/forgot-password')
  })

  test('the form asks for a mail and answers the same whoever the login belongs to', async () => {
    const setup = loginWith()
    setup.answer('requestPasswordReset', null)
    const { wrapper } = await onPage(setup, 'forgot-password')
    await wrapper.get('#login').setValue(' alice@acme.test ')
    await submitted(wrapper)
    expect(setup.calls).toEqual([{ operation: 'requestPasswordReset', args: ['alice@acme.test'] }])
    expect(wrapper.get('[data-testid="reset-requested"]').text()).toBe(loginEn['forgot.sent'])
    expect(wrapper.find('form').exists()).toBe(false)
  })

  test('without an email the administrator helps, which the page says to everybody, before and after the request', async () => {
    const setup = loginWith()
    setup.answer('requestPasswordReset', null)
    const { wrapper } = await onPage(setup, 'forgot-password')
    expect(wrapper.get('[data-testid="no-email"]').text()).toBe(loginEn['forgot.noEmail'])
    await wrapper.get('#login').setValue('0042')
    await submitted(wrapper)
    expect(wrapper.get('[data-testid="reset-requested"]').text()).toBe(loginEn['forgot.sent'])
    expect(wrapper.get('[data-testid="no-email"]').text()).toBe(loginEn['forgot.noEmail'])
  })

  test('a limit on mails says how long to wait and keeps the form', async () => {
    const setup = loginWith()
    setup.answer('requestPasswordReset', refused(429, 600))
    const { wrapper } = await onPage(setup, 'forgot-password')
    await wrapper.get('#login').setValue('alice@acme.test')
    await submitted(wrapper)
    expect(wrapper.get('[role="alert"]').text()).toContain('10 minutes')
    expect(wrapper.find('form').exists()).toBe(true)
  })

  test('a server that cannot be reached is told apart from a refusal', async () => {
    const setup = loginWith()
    setup.answer('requestPasswordReset', new TypeError('Failed to fetch'))
    const { wrapper } = await onPage(setup, 'forgot-password')
    await wrapper.get('#login').setValue('alice@acme.test')
    await submitted(wrapper)
    expect(wrapper.get('[role="alert"]').text()).toContain('could not be reached')
  })
})

describe('the language', () => {
  test('is the first one of the browser that the page speaks, with <html lang>, and detecting it writes nothing', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    const i18n = testI18n(['de-DE', 'ru-RU'])
    const { wrapper } = await mounted(setup, null, 'login', null, i18n)
    setup.release.upgradeRequired()
    await flushPromises()
    expect(wrapper.get('[data-testid="update-banner"] p').text()).toBe('Страница устарела. Перезагрузите её, чтобы продолжить.')
    expect(document.documentElement.lang).toBe('ru')
    expect(i18n.stored).toEqual(new Map())
  })

  test('is English in tests, for the shared answers too', async () => {
    const setup = loginWith()
    setup.answer('startFlow', refused(500))
    const { wrapper } = await mounted(setup)
    expect(document.documentElement.lang).toBe('en')
    expect(wrapper.get('[role="alert"]').text()).toBe(uiEn['problem.unexpected'])
  })
})

describe('releases on screen', () => {
  test('a new release shows a banner and keeps the form', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    const { wrapper } = await mounted(setup)
    await wrapper.get('#password').setValue('typed so far')
    setup.release.observe('2.0.0')
    await flushPromises()
    expect(wrapper.get('[data-testid="update-banner"]').text()).toContain('next step')
    expect((wrapper.get('#password').element as HTMLInputElement).value).toBe('typed so far')
  })

  test('426 keeps what was typed and offers a reload', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    setup.answer('submitPassword', refused(426))
    const { wrapper, reloadPage } = await mounted(setup)
    await wrapper.get('#password').setValue('typed before the release')
    await wrapper.get('form').trigger('submit')
    setup.release.upgradeRequired()
    await settled()
    expect((wrapper.get('#password').element as HTMLInputElement).value).toBe('typed before the release')
    await wrapper.get('[data-testid="update-banner"] button').trigger('click')
    expect(reloadPage).toHaveBeenCalledOnce()
  })

  test('without a new release there is no banner', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    const { wrapper } = await mounted(setup)
    expect(wrapper.find('[data-testid="update-banner"]').exists()).toBe(false)
  })
})

interface Screen {
  name: string
  page: Page
  token?: string
  credentials?: boolean
  flow?: ReturnType<typeof flowAt>
  title: keyof LoginTexts
  shows: keyof LoginTexts
  search?: string
  refused?: boolean
}

const SCREENS: readonly Screen[] = [
  { name: 'the first step', page: 'login', flow: flowAt('IDENTIFY'), credentials: true, title: 'title.signIn', shows: 'identify.passkey' },
  { name: 'the password', page: 'login', flow: flowAt('PASSWORD'), title: 'title.signIn', shows: 'password.forgot' },
  { name: 'a TOTP code', page: 'login', flow: flowAt('SECOND_FACTOR', ['TOTP', 'RECOVERY_CODE']), title: 'title.signIn', shows: 'secondFactor.insteadRecoveryCode' },
  { name: 'a passkey', page: 'login', flow: flowAt('SECOND_FACTOR', ['PASSKEY']), credentials: true, title: 'title.signIn', shows: 'secondFactor.passkeyPrompt' },
  { name: 'a second factor to set up', page: 'login', flow: flowAt('ENROLL_MFA', ['PASSKEY', 'TOTP']), credentials: true, title: 'title.signIn', shows: 'enroll.totp' },
  { name: 'an invitation', page: 'invite', token: 'mail-token', title: 'title.invitation', shows: 'invitation.intro' },
  { name: 'a forgotten password', page: 'forgot-password', title: 'title.forgotPassword', shows: 'forgot.back' },
  { name: 'a reset link', page: 'reset-password', token: 'mail-token', title: 'title.resetPassword', shows: 'reset.newLink' },
  { name: 'a new address', page: 'confirm-email', token: 'mail-token', title: 'title.confirmEmail', shows: 'confirmEmail.submit' },
  { name: 'the link of a new device', page: 'add-device', token: 'qr-token', credentials: true, title: 'title.addDevice', shows: 'addDevice.intro' },
  { name: 'the code of a new device', page: 'add-device', credentials: true, title: 'title.addDevice', shows: 'addDevice.typed' },
  { name: 'a service without access', page: 'no-access', search: REFUSED, refused: true, title: 'title.noAccess', shows: 'noAccess.switch' },
  { name: 'a service that needs an email', page: 'no-access', search: `${REFUSED}&reason=email`, refused: true, title: 'title.noAccess', shows: 'noAccess.addEmail' },
  { name: 'a failed login', page: 'failed', search: '?reference=K7QM-3XRD', title: 'title.failed', shows: 'failed.text' },
]

describe.each<[Locale, string]>([
  ['en', 'en-US'],
  ['ru', 'ru-RU'],
])('every screen in %s', (locale, language) => {
  test.each(SCREENS.map((it) => [it.name, it] as const))('%s', async (_, screen) => {
    const setup = loginWith(screen.search === undefined ? {} : { search: screen.search })
    if (screen.flow) setup.answer('startFlow', screen.flow)
    if (screen.refused) setup.answer('getRefusedLogin', EXPENSES)
    const credentials = screen.credentials ? ({} as CredentialsContainer) : null
    const { wrapper } = await mounted(setup, credentials, screen.page, screen.token ?? null, testI18n([language]))
    expect(wrapper.get('h1').text()).toBe(LOGIN_TEXTS[locale][screen.title])
    expect(document.title).toBe(LOGIN_TEXTS[locale][screen.title])
    expect(wrapper.text()).toContain(LOGIN_TEXTS[locale][screen.shows])
    expect(wrapper.get('[data-testid="auth-host"]').text()).toBe('acme.idp.test')
    expect((wrapper.get('[data-testid="language-switcher"]').element as HTMLSelectElement).value).toBe(locale)
  })
})

describe('the field of the login', () => {
  const pages: Page[] = ['login', 'forgot-password', 'add-device']

  test.each(pages)('takes an email or a username on the page %s', async (page) => {
    const setup = loginWith()
    if (page === 'login') setup.answer('startFlow', flowAt('IDENTIFY'))
    const { wrapper } = await mounted(setup, {} as CredentialsContainer, page)
    expect(wrapper.get('label[for="login"]').text()).toBe('Email or username')
    expect(wrapper.get('#login').attributes('type')).toBe('text')
  })
})

describe('a new device', () => {
  const OPTIONS = {
    login: 'grace@acme.test',
    options: {
      challenge: 'AQ',
      rpId: 'acme.idp.test',
      userHandle: 'Ag',
      algorithms: [-7],
      excludeCredentials: [],
      residentKey: 'required',
      userVerification: 'required',
      attestation: 'none',
    },
  }
  const PASSKEY = { attestationObject: 'Ag', clientDataJson: 'Aw' }

  function creating(answer?: DOMException) {
    const asked: CredentialCreationOptions[] = []
    const buffer = (value: number) => new Uint8Array([value]).buffer
    const create = async (options: CredentialCreationOptions) => {
      asked.push(options)
      if (answer) throw answer
      return { type: 'public-key', rawId: buffer(1), response: { attestationObject: buffer(2), clientDataJSON: buffer(3) } }
    }
    return { asked, credentials: { create } as unknown as CredentialsContainer }
  }

  test('follows the link, creates a passkey named by the account and is sent to sign in', async () => {
    const setup = loginWith()
    setup.answer('beginDevicePasskey', OPTIONS)
    setup.answer('finishDevicePasskey', { recoveryCodes: [] })
    const { asked, credentials } = creating()
    const { wrapper } = await mounted(setup, credentials, 'add-device', 'qr-token')
    expect(setup.calls).toEqual([])
    expect(wrapper.find('input').exists()).toBe(false)

    await submitted(wrapper)

    expect(setup.calls).toEqual([
      { operation: 'beginDevicePasskey', args: [{ token: 'qr-token' }] },
      { operation: 'finishDevicePasskey', args: [{ proof: { token: 'qr-token' }, passkey: PASSKEY }] },
    ])
    expect(asked[0]?.publicKey?.user.name).toBe('grace@acme.test')
    expect(wrapper.get('[data-testid="device-added"]').text()).toBe(loginEn['addDevice.done'])
    expect(wrapper.find('[data-testid="recovery-codes"]').exists()).toBe(false)
    expect(wrapper.get('a.button--primary').attributes('href')).toBe('/login/')
  })

  test('without a link takes the login and the code, and shows the first recovery codes', async () => {
    const setup = loginWith()
    setup.answer('beginDevicePasskey', OPTIONS)
    setup.answer('finishDevicePasskey', { recoveryCodes: ['one', 'two'] })
    const { wrapper } = await mounted(setup, creating().credentials, 'add-device')
    await wrapper.get('#login').setValue(' grace@acme.test ')
    await wrapper.get('#device-code').setValue(' ABCDE-FGHIJ ')
    await submitted(wrapper)
    expect(setup.calls[0]?.args).toEqual([{ login: 'grace@acme.test', code: 'ABCDE-FGHIJ' }])
    expect(wrapper.findAll('[data-testid="recovery-codes"] li').map((it) => it.text())).toEqual(['one', 'two'])
  })

  test('says that a code is refused and keeps what was typed', async () => {
    const setup = loginWith()
    setup.answer('beginDevicePasskey', refused(422))
    const { asked, credentials } = creating()
    const { wrapper } = await mounted(setup, credentials, 'add-device')
    await wrapper.get('#login').setValue('grace@acme.test')
    await wrapper.get('#device-code').setValue('ABCDE-FGHIJ')
    await submitted(wrapper)
    expect(asked).toEqual([])
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn['addDevice.refused'])
    expect((wrapper.get('#device-code').element as HTMLInputElement).value).toBe('ABCDE-FGHIJ')
  })

  test.each([
    ['NotAllowedError', 'addDevice.notCreated', 0],
    ['InvalidStateError', 'addDevice.alreadyHere', 1],
  ] as const)('a browser that answers %s spends no code and says why', async (name, text, links) => {
    const setup = loginWith()
    setup.answer('beginDevicePasskey', OPTIONS)
    const { wrapper } = await mounted(setup, creating(new DOMException('No', name)).credentials, 'add-device', 'qr-token')
    await submitted(wrapper)
    expect(setup.calls.map((it) => it.operation)).toEqual(['beginDevicePasskey'])
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn[text])
    expect(wrapper.findAll('a[href="/login/"]')).toHaveLength(links)
  })

  test('a browser without passkeys is told so and shows no form', async () => {
    const { wrapper } = await mounted(loginWith(), null, 'add-device', 'qr-token')
    expect(wrapper.find('form').exists()).toBe(false)
    expect(wrapper.get('[role="alert"]').text()).toBe(loginEn['addDevice.unsupported'])
  })
})

describe('one primary action', () => {
  test.each(SCREENS.map((it) => [it.name, it] as const))('on %s', async (_, screen) => {
    const setup = loginWith(screen.search === undefined ? {} : { search: screen.search })
    if (screen.flow) setup.answer('startFlow', screen.flow)
    if (screen.refused) setup.answer('getRefusedLogin', EXPENSES)
    const credentials = screen.credentials ? ({} as CredentialsContainer) : null
    const { wrapper } = await mounted(setup, credentials, screen.page, screen.token ?? null)
    expect(wrapper.findAll('.button--primary')).toHaveLength(1)
  })
})

describe('the state of the flow', () => {
  test('loading is announced as a status', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    const wrapper = mount(App, {
      props: { login: setup.login, release: setup.release, credentials: null, host: 'acme.idp.test', reloadPage: () => {} },
      global: { plugins: [testI18n()] },
    })
    expect(wrapper.get('[role="status"]').text()).toBe(loginEn['flow.loading'])
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    await settled()
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
  })

  test('an expired flow is an alert with the way back, and shows no form', async () => {
    const setup = loginWith({ search: `?flow=${FLOW_ID}` })
    setup.answer('getFlow', refused(410))
    const { wrapper } = await mounted(setup)
    const alert = wrapper.get('[role="alert"]')
    expect(alert.attributes('data-testid')).toBe('flow-expired')
    expect(alert.text()).toContain(loginEn['flow.expired'])
    expect(alert.get('a').text()).toBe(loginEn['flow.restart'])
    expect(wrapper.find('form').exists()).toBe(false)
  })

  test('an expired flow reads in Russian', async () => {
    const setup = loginWith({ search: `?flow=${FLOW_ID}` })
    setup.answer('getFlow', refused(410))
    const { wrapper } = await mounted(setup, null, 'login', null, testI18n(['ru']))
    expect(wrapper.get('[role="alert"]').text()).toContain(LOGIN_TEXTS.ru['flow.expired'])
    expect(wrapper.get('[role="alert"] a').text()).toBe(LOGIN_TEXTS.ru['flow.restart'])
  })

  test('a flow that cannot start is an alert with the problem, and shows no form', async () => {
    const setup = loginWith()
    setup.answer('startFlow', new TypeError('Failed to fetch'))
    const { wrapper } = await mounted(setup)
    const alert = wrapper.get('[role="alert"]')
    expect(alert.attributes('data-testid')).toBe('flow-failed')
    expect(alert.text()).toBe(uiEn['problem.unreachable'])
    expect(wrapper.find('form').exists()).toBe(false)
  })

  test('a failed flow reads in Russian', async () => {
    const setup = loginWith()
    setup.answer('startFlow', refused(500))
    const { wrapper } = await mounted(setup, null, 'login', null, testI18n(['ru']))
    expect(wrapper.get('[role="alert"]').text()).toBe(UI_TEXTS.ru['problem.unexpected'])
  })

  test('a refused answer keeps the step and shows the problem as an alert inside its form', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    setup.answer('submitPassword', refused(429, 12))
    const { wrapper } = await mounted(setup)
    await wrapper.get('#password').setValue('wrong')
    await submitted(wrapper)
    expect(wrapper.get('form [role="alert"]').text()).toBe('Too many attempts. Try again in 12 seconds.')
  })

  test('a refusal by the budget of new devices says to use a known device, in the language of the page', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('PASSWORD'))
    setup.answer('submitPassword', refused(429, 12, 'new_device_limited'))
    setup.answer('submitPassword', refused(429, null, 'new_device_limited'))
    const { wrapper } = await mounted(setup, null, 'login', null, testI18n(['ru']))
    await wrapper.get('#password').setValue('wrong')
    await submitted(wrapper)
    expect(wrapper.get('form [role="alert"]').text()).toBe(
      'Слишком много попыток входа с новых устройств. Попробуйте снова через 12 секунд или войдите с устройства, с которого уже входили.',
    )
    expect(wrapper.find('form').exists()).toBe(true)
    await submitted(wrapper)
    expect(wrapper.get('form [role="alert"]').text()).toBe(LOGIN_TEXTS.ru['problem.newDeviceLimitedWithoutWait'])
  })
})

describe('the account on later steps', () => {
  test('the first step does not name it, the next ones show it read-only', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('submitLogin', flowAt('PASSWORD'))
    setup.answer('submitPassword', flowAt('SECOND_FACTOR', ['TOTP']))
    const { wrapper } = await mounted(setup)
    expect(wrapper.find('[data-testid="flow-login"]').exists()).toBe(false)
    await wrapper.get('#login').setValue(' alice@acme.test ')
    await submitted(wrapper)
    expect(wrapper.get('[data-testid="flow-login"]').text()).toBe('alice@acme.test')
    expect(wrapper.find('input[readonly][hidden]').attributes('value')).toBe('alice@acme.test')
    expect(wrapper.find('input:not([hidden])[name="username"]').exists()).toBe(false)
    await wrapper.get('#password').setValue('secret')
    await submitted(wrapper)
    expect(wrapper.find('[data-step="SECOND_FACTOR"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="flow-login"]').text()).toBe('alice@acme.test')
  })

  test('offers no way to change it, since a new flow would lose the request of the application', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('submitLogin', flowAt('PASSWORD'))
    const { wrapper } = await mounted(setup)
    await wrapper.get('#login').setValue('alice@acme.test')
    await submitted(wrapper)
    expect(wrapper.findAll('a').map((it) => it.attributes('href'))).toEqual(['/login/forgot-password'])
    expect(wrapper.findAll('button').map((it) => it.text())).toEqual([loginEn['password.submit']])
  })

  test('stays shown while the recovery codes are', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('submitLogin', flowAt('ENROLL_MFA', ['TOTP']))
    setup.answer('beginTotpEnrollment', { secret: 'JBSWY3DPEHPK3PXP' })
    setup.answer('confirmTotpEnrollment', { ...flowAt('COMPLETE'), recoveryCodes: ['aaaa-bbbb'] })
    const { wrapper } = await mounted(setup)
    await wrapper.get('#login').setValue('alice@acme.test')
    await submitted(wrapper)
    await wrapper.get('button').trigger('click')
    await settled()
    await wrapper.get('#totp').setValue('123456')
    await submitted(wrapper)
    expect(wrapper.find('[data-step="RECOVERY_CODES"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="flow-login"]').text()).toBe('alice@acme.test')
  })

  test('is not the address typed before a passkey, which picks the account itself', async () => {
    const setup = loginWith()
    setup.answer('startFlow', flowAt('IDENTIFY'))
    setup.answer('submitLogin', refused(429, 12))
    setup.answer('beginPasskeyLogin', { challenge: 'AAAA', rpId: 'acme.idp.test', userVerification: 'required' })
    setup.answer('submitPasskey', flowAt('ENROLL_MFA', ['TOTP']))
    const { wrapper } = await mounted(setup, passkeyCredentials())
    await wrapper.get('#login').setValue('alice@acme.test')
    await submitted(wrapper)
    expect(wrapper.find('[data-step="IDENTIFY"]').exists()).toBe(true)

    const passkey = wrapper.findAll('button').find((it) => it.text() === loginEn['identify.passkey'])
    await passkey?.trigger('click')
    await settled()
    expect(wrapper.find('[data-step="ENROLL_MFA"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="flow-login"]').exists()).toBe(false)
  })

  test('is not shown after a reload, which forgets it, nor on the pages of mail links', async () => {
    const reloaded = loginWith({ search: `?flow=${FLOW_ID}` })
    reloaded.answer('getFlow', flowAt('PASSWORD'))
    expect((await mounted(reloaded)).wrapper.find('[data-testid="flow-login"]').exists()).toBe(false)
    expect((await onPage(loginWith(), 'forgot-password')).wrapper.find('[data-testid="flow-login"]').exists()).toBe(false)
  })
})

describe('a service that lets the user not in', () => {
  const copying = (writeText: (text: string) => Promise<void>) => vi.stubGlobal('navigator', { clipboard: { writeText } })
  const button = (wrapper: Awaited<ReturnType<typeof mounted>>['wrapper'], text: keyof LoginTexts) =>
    wrapper.findAll('button').find((it) => it.text() === loginEn[text])

  afterEach(() => vi.unstubAllGlobals())

  test('is named with the user, the time and the reference, and starts no flow', async () => {
    const setup = loginWith({ search: REFUSED })
    setup.answer('getRefusedLogin', EXPENSES)
    const { wrapper } = await onPage(setup, 'no-access')
    expect(setup.calls).toEqual([{ operation: 'getRefusedLogin', args: [APPLICATION] }])
    expect(wrapper.get('[data-testid="no-access"]').text()).toContain('You do not have access to Expenses.')
    const values = wrapper.findAll('[data-testid="refusal"] dd').map((it) => it.text())
    expect(values).toHaveLength(4)
    expect(values).toEqual(expect.arrayContaining(['Expenses', 'grace@acme.test', 'K7QM-3XRD']))
    expect(wrapper.get('.auth-link a').attributes('href')).toBe('https://expenses.idp.test/')
  })

  test('gives the administrator all of it in one copy', async () => {
    const copied: string[] = []
    copying(async (text) => void copied.push(text))
    const setup = loginWith({ search: REFUSED })
    setup.answer('getRefusedLogin', EXPENSES)
    const { wrapper } = await onPage(setup, 'no-access')
    await button(wrapper, 'noAccess.copy')?.trigger('click')
    await settled()
    expect(copied[0]?.split('\n')).toHaveLength(5)
    for (const part of ['Expenses', 'grace@acme.test', 'K7QM-3XRD']) expect(copied[0]).toContain(part)
    expect(wrapper.text()).toContain(loginEn['noAccess.copied'])
  })

  test('says how to copy by hand where the browser refuses', async () => {
    copying(() => Promise.reject(new Error('denied')))
    const setup = loginWith({ search: REFUSED })
    setup.answer('getRefusedLogin', EXPENSES)
    const { wrapper } = await onPage(setup, 'no-access')
    await button(wrapper, 'noAccess.copy')?.trigger('click')
    await settled()
    expect(wrapper.text()).toContain(loginEn['noAccess.notCopied'])
  })

  test('takes another account after a logout, and stays when that fails', async () => {
    const setup = loginWith({ search: REFUSED })
    setup.answer('getRefusedLogin', EXPENSES)
    setup.answer('logout', new TypeError('offline'), null)
    const { wrapper } = await onPage(setup, 'no-access')
    await button(wrapper, 'noAccess.switch')?.trigger('click')
    await settled()
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
    expect(setup.navigation.assigned).toEqual([])
    await button(wrapper, 'noAccess.switch')?.trigger('click')
    await settled()
    expect(setup.navigation.assigned).toEqual(['https://expenses.idp.test/'])
  })

  test('without a session still says what happened, and names nothing', async () => {
    const setup = loginWith({ search: REFUSED })
    setup.answer('getRefusedLogin', refused(401))
    const { wrapper } = await onPage(setup, 'no-access')
    expect(wrapper.get('[data-testid="no-access"]').text()).toBe(loginEn['noAccess.textUnnamed'])
    expect(wrapper.text()).toContain('K7QM-3XRD')
    expect(button(wrapper, 'noAccess.switch')).toBeUndefined()
  })

  test('for want of an email says so, leads to where one is added and asks the administrator for just that', async () => {
    const copied: string[] = []
    copying(async (text) => void copied.push(text))
    const setup = loginWith({ search: `${REFUSED}&reason=email` })
    setup.answer('getRefusedLogin', { ...EXPENSES, login: '0042' })
    const { wrapper } = await onPage(setup, 'no-access')
    expect(wrapper.get('[data-testid="no-access"]').text()).toContain('Expenses needs an email address, and your account has none.')
    const add = wrapper.get('a.button--primary')
    expect(add.text()).toBe(loginEn['noAccess.addEmail'])
    expect(add.attributes('href')).toBe('/console/security#email')
    await button(wrapper, 'noAccess.copy')?.trigger('click')
    await settled()
    expect(copied[0]?.split('\n')[0]).toBe(loginEn['noAccess.requestEmail'])
    expect(copied[0]).toContain('0042')
  })

  test('for want of an email and without a session names nothing, and still leads to where one is added', async () => {
    const setup = loginWith({ search: `${REFUSED}&reason=email` })
    setup.answer('getRefusedLogin', refused(401))
    const { wrapper } = await onPage(setup, 'no-access')
    expect(wrapper.get('[data-testid="no-access"]').text()).toBe(loginEn['noAccess.needsEmailUnnamed'])
    expect(wrapper.find('a[href="/console/security#email"]').exists()).toBe(true)
  })

  test('for a reason the page does not know reads as without one', async () => {
    const setup = loginWith({ search: `${REFUSED}&reason=phone` })
    setup.answer('getRefusedLogin', EXPENSES)
    const { wrapper } = await onPage(setup, 'no-access')
    expect(wrapper.get('[data-testid="no-access"]').text()).toContain('You do not have access to Expenses.')
    expect(wrapper.find('a[href="/console/security#email"]').exists()).toBe(false)
  })

  test('from an address that names nothing asks the API nothing', async () => {
    const setup = loginWith({ search: '?application=nonsense' })
    const { wrapper } = await onPage(setup, 'no-access')
    expect(setup.calls).toEqual([])
    expect(wrapper.find('[data-testid="refusal"]').exists()).toBe(false)
    expect(wrapper.text()).toContain(loginEn['noAccess.textUnnamed'])
  })
})

describe('a login that failed', () => {
  test('shows the reference, starts no flow and leads to the own account', async () => {
    const setup = loginWith({ search: '?reference=K7QM-3XRD' })
    const { wrapper } = await onPage(setup, 'failed')
    expect(setup.calls).toEqual([])
    expect(wrapper.get('[data-testid="reference"]').text()).toBe('K7QM-3XRD')
    expect(wrapper.get('a').attributes('href')).toBe('/login/')
  })

  test('without a reference leaves that line out', async () => {
    const { wrapper } = await onPage(loginWith({ search: '?reference=ask%20Bob' }), 'failed')
    expect(wrapper.find('[data-testid="reference"]').exists()).toBe(false)
  })
})
