import { ApiError } from '@idp/api-client'
import { qrModules } from '@idp/ui'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { consoleEn } from './i18n'
import {
  bodyButton,
  button,
  chooseFrom,
  click,
  clickInBody,
  consoleAt,
  EMAIL,
  factorsWith,
  freshLoginTo,
  hasButton,
  inBody,
  refused,
  sessionsOf,
  settle,
  signOut,
  submit,
} from './testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
  document.documentElement.lang = ''
  document.title = ''
})

async function start(page: Awaited<ReturnType<typeof consoleAt>>) {
  mounted = await page.start()
  return mounted
}

const PASSKEY = {
  id: '0b8f6c52-41d7-4f0e-9a1a-1f3f1f8e2c10',
  createdAt: '2026-10-01T10:00:00Z',
  lastUsedAt: null,
  backedUp: true,
}

const shownCodes = () => inBody('[role="dialog"] [data-testid="recovery-codes"] li').map((it) => it.textContent?.trim())

/** The offer stands in the section of the factor that changed, so it is on the screen where the user pressed. */
const offerOf = (wrapper: VueWrapper) => wrapper.find('[data-testid="end-sessions-offer"]').element.closest('section')?.querySelector('h2')?.textContent

async function signedIn(path = '/', factors = factorsWith(), options: Parameters<typeof consoleAt>[1] = {}) {
  const page = await consoleAt(path, options)
  page.answer('getFactors', factors)
  page.answer('getSessions', sessionsOf('other'))
  return page
}

describe('every page', () => {
  test.each(['/', '/sessions'])('%s shows the account and a way to sign out', async (path) => {
    const wrapper = await start(await signedIn(path))
    expect(wrapper.get('[data-testid="account-email"]').text()).toBe(EMAIL)
    expect(wrapper.get('button[aria-label="Account menu"]').attributes('aria-haspopup')).toBe('menu')
  })

  test('without a session the browser goes to the login once, however many requests are refused', async () => {
    const page = await consoleAt('/')
    page.answer('getFactors', refused(401))
    page.answer('getSessions', refused(401))
    await start(page)
    expect(page.browser.assigned).toEqual(['/login/'])
  })

  test('a page that finds no session comes back after the login with its filters', async () => {
    const page = await consoleAt('/admin/users?status=BLOCKED&page=2#danger')
    page.answer('getSessions', refused(401))
    await start(page)
    expect(page.browser.assigned).toEqual([`/login/?return=${encodeURIComponent('/console/admin/users?status=BLOCKED&page=2#danger')}`])
  })

  test('an address with a section scrolls to it once the page has read what it shows, and only once', async () => {
    const scrolled = vi.spyOn(HTMLElement.prototype, 'scrollIntoView')
    const page = await signedIn('/security#recovery-codes', factorsWith({ totp: true, recoveryCodesLeft: 3 }))
    const wrapper = await start(page)
    expect(scrolled.mock.contexts).toEqual([wrapper.get('#recovery-codes').element])
    await page.router.push('/sessions')
    await settle()
    await page.router.push('/security#recovery-codes')
    await settle()
    expect(scrolled).toHaveBeenCalledOnce()
    scrolled.mockRestore()
  })

  test('a server that cannot be reached is named, and no account is shown', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', new TypeError('Failed to fetch'))
    const wrapper = await start(page)
    expect(wrapper.get('[role="alert"]').text()).toContain('could not be reached')
    expect(wrapper.find('[data-testid="account-email"]').exists()).toBe(false)
  })

  test('the first page of a user is that of their sign-in methods, which stays marked in the menu', async () => {
    const wrapper = await start(await signedIn('/'))
    expect(wrapper.get('h1').text()).toBe('Sign-in methods')
    expect(wrapper.findAll('a[aria-current="page"]').map((it) => it.text())).toEqual(['Sign-in methods'])
  })

  test('the first page reads an account that fails only once, and shows the way to the sign-in methods', async () => {
    const page = await consoleAt('/')
    page.answer('getSessions', refused(503))
    page.answer('getFactors', factorsWith())
    const wrapper = await start(page)
    await settle()
    expect(wrapper.get('h1').text()).toBe('Sign-in methods')
    expect(page.called('getSessions').length).toBeLessThanOrEqual(2)
  })

  test('an unknown path leads to the first page', async () => {
    const page = await signedIn('/nowhere')
    const wrapper = await start(page)
    expect(page.router.currentRoute.value.name).toBe('home')
    expect(wrapper.get('h1').text()).toBe('Sign-in methods')
  })
})

describe('the password', () => {
  test('recommends 15 characters and changes with the current one, ending the other sessions when asked', async () => {
    const page = await signedIn()
    page.answer('changePassword', undefined)
    const wrapper = await start(page)
    expect(wrapper.get('#new-password-hint').text()).toContain('15 or more is recommended')
    expect(wrapper.get('#current-password').attributes('type')).toBe('password')
    expect(wrapper.get('#new-password').attributes('type')).toBe('password')

    await wrapper.get('#current-password').setValue('old password')
    await wrapper.get('#new-password').setValue('a new long password')
    await wrapper.get('input[name="end-other-sessions"]').setValue(true)
    await wrapper.get('form').trigger('submit')
    await settle()

    expect(page.called('changePassword')[0]?.args).toEqual([
      { currentPassword: 'old password', newPassword: 'a new long password', endOtherSessions: true },
    ])
    expect(wrapper.get('[data-testid="password-changed"]').attributes('role')).toBe('status')
    expect((wrapper.get('#current-password').element as HTMLInputElement).value).toBe('')
    expect(page.called('getSessions').length).toBeGreaterThan(1)
  })

  test('keeps the other sessions unless asked', async () => {
    const page = await signedIn()
    page.answer('changePassword', undefined)
    const wrapper = await start(page)
    await wrapper.get('#current-password').setValue('old')
    await wrapper.get('#new-password').setValue('new')
    await wrapper.get('form').trigger('submit')
    await settle()
    expect(page.called('changePassword')[0]?.args).toEqual([{ currentPassword: 'old', newPassword: 'new', endOtherSessions: false }])
  })

  test('a refusal names both passwords and keeps what was typed', async () => {
    const page = await signedIn()
    page.answer('changePassword', refused(422))
    const wrapper = await start(page)
    await wrapper.get('#current-password').setValue('wrong')
    await wrapper.get('#new-password').setValue('new password')
    await wrapper.get('form').trigger('submit')
    await settle()
    expect(wrapper.get('[role="alert"]').text()).toBe(consoleEn['problem.passwordRefused'])
    expect((wrapper.get('#new-password').element as HTMLInputElement).value).toBe('new password')
    expect(wrapper.find('[data-testid="password-changed"]').exists()).toBe(false)
  })
})

describe('the email of a user without one', () => {
  const NEW = 'ivan@acme.test'

  async function withoutEmail(path = '/security', options: Parameters<typeof consoleAt>[1] = {}) {
    const page = await consoleAt(path, options)
    page.answer('getFactors', factorsWith())
    page.answer('getSessions', { ...sessionsOf(), email: null, username: '0042' })
    return page
  }

  async function asked(wrapper: VueWrapper, address = NEW) {
    await wrapper.get('#new-email').setValue(address)
    await submit(wrapper, 'email-form')
  }

  test('is not asked for when the user has one', async () => {
    const wrapper = await start(await signedIn('/security'))
    expect(wrapper.find('#email').exists()).toBe(false)
    expect(wrapper.find('[data-testid="email-form"]').exists()).toBe(false)
  })

  test('is not asked for before the account is read', async () => {
    const page = await consoleAt('/security')
    page.answer('getFactors', factorsWith())
    page.answer('getSessions', refused(503))
    expect((await start(page)).find('[data-testid="email-form"]').exists()).toBe(false)
  })

  test('gets a mail with a link, and the page says what waits and what changes with the address', async () => {
    const page = await withoutEmail()
    page.answer('requestEmailChange', undefined)
    const wrapper = await start(page)
    expect(wrapper.get('#new-email').attributes('type')).toBe('email')
    expect(wrapper.get('#new-email-hint').text()).toBe(consoleEn['email.consequence'])
    await asked(wrapper, ` ${NEW} `)
    expect(page.called('requestEmailChange').map((it) => it.args)).toEqual([[NEW]])
    const sent = wrapper.get('[data-testid="email-requested"]')
    expect(sent.attributes('role')).toBe('status')
    expect(sent.text()).toContain(`We sent a link to ${NEW}.`)
    expect(wrapper.get('[data-testid="account-email"]').text()).toBe('0042')
  })

  test('has its section scrolled to from another page', async () => {
    const scrolled = vi.spyOn(HTMLElement.prototype, 'scrollIntoView')
    const wrapper = await start(await withoutEmail('/security#email'))
    expect(scrolled.mock.contexts).toEqual([wrapper.get('#email').element])
    scrolled.mockRestore()
  })

  test('needs a fresh login, which leads back to the section', async () => {
    const page = await withoutEmail()
    page.answer('requestEmailChange', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await asked(wrapper)
    expect(wrapper.get('#email [role="alert"] a').attributes('href')).toBe(freshLoginTo('/security#email'))
    expect(wrapper.find('[data-testid="email-requested"]').exists()).toBe(false)
  })

  test.each([
    [422, 'problem.emailRefused'],
    [409, 'email.managed'],
  ] as const)('is refused with %i, which the page explains and keeps what was typed', async (status, text) => {
    const page = await withoutEmail()
    page.answer('requestEmailChange', refused(status))
    const wrapper = await start(page)
    await asked(wrapper)
    expect(wrapper.findAll('#email [role="alert"]').map((it) => it.text())).toEqual([consoleEn[text]])
    expect(wrapper.get<HTMLInputElement>('#new-email').element.value).toBe(NEW)
    expect(wrapper.find('[data-testid="email-requested"]').exists()).toBe(false)
  })

  test('says how long to wait after too many requests, and no more that a link was sent', async () => {
    const page = await withoutEmail()
    page.answer('requestEmailChange', undefined, new ApiError(429, 600))
    const wrapper = await start(page)
    await asked(wrapper)
    await asked(wrapper, 'other@acme.test')
    expect(wrapper.get('#email [role="alert"]').text()).toContain('10 minutes')
    expect(wrapper.find('[data-testid="email-requested"]').exists()).toBe(false)
  })

  test('is sent once, however often the button is pressed', async () => {
    const page = await withoutEmail()
    page.answer('requestEmailChange', new Promise(() => undefined))
    const wrapper = await start(page)
    await wrapper.get('#new-email').setValue(NEW)
    const press = async () => {
      wrapper.get<HTMLButtonElement>('[data-testid="email-form"] button').element.click()
      await settle()
    }
    await press()
    await press()
    expect(page.called('requestEmailChange')).toHaveLength(1)
    expect(wrapper.get('[data-testid="email-form"] button').attributes('disabled')).toBeDefined()
  })

  test('is not asked for any more once it is confirmed and the account is read anew', async () => {
    const page = await consoleAt('/security')
    page.answer('getFactors', factorsWith())
    page.answer('getSessions', { ...sessionsOf(), email: null, username: '0042' }, { ...sessionsOf(), email: NEW, username: '0042' })
    const wrapper = await start(page)
    expect(wrapper.find('#email').exists()).toBe(true)
    await page.queries.invalidateQueries({ queryKey: ['account', 'sessions'] })
    await settle()
    expect(wrapper.find('#email').exists()).toBe(false)
    expect(wrapper.get('[data-testid="account-email"]').text()).toBe(NEW)
  })
})

describe('TOTP', () => {
  test('a new secret is shown in groups with a link for this account, and its code brings recovery codes once', async () => {
    const page = await signedIn()
    page.answer('getFactors', factorsWith(), factorsWith({ totp: true, recoveryCodesLeft: 2 }))
    page.answer('beginTotp', { secret: 'JBSWY3DPEHPK3PXP' })
    page.answer('confirmTotp', { recoveryCodes: ['code-1', 'code-2'] })
    const wrapper = await start(page)

    await click(wrapper, 'Set up an authenticator app')
    expect(wrapper.get('[data-testid="totp-secret"]').text()).toBe('JBSW Y3DP EHPK 3PXP')
    const link = wrapper.get('a[href^="otpauth:"]').attributes('href') ?? ''
    expect(link).toContain(`otpauth://totp/${encodeURIComponent(`acme.idp.test:${EMAIL}`)}?secret=JBSWY3DPEHPK3PXP`)
    expect(wrapper.get('[data-testid="qr-code"] path').attributes('d')).toBe(qrModules(link).path)

    await wrapper.get('#totp').setValue(' 123456 ')
    await wrapper.get('[data-testid="totp-form"]').trigger('submit')
    await settle()
    expect(page.called('confirmTotp')[0]?.args).toEqual(['123456'])
    expect(shownCodes()).toEqual(['code-1', 'code-2'])
    expect(wrapper.get('[data-testid="totp-status"]').text()).toContain('is set up')

    await clickInBody('I have saved them')
    expect(shownCodes()).toEqual([])
    expect(offerOf(wrapper)).toBe(consoleEn['totp.title'])
  })

  test('a wrong code is refused and the secret stays on screen', async () => {
    const page = await signedIn()
    page.answer('beginTotp', { secret: 'JBSWY3DPEHPK3PXP' })
    page.answer('confirmTotp', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'Set up an authenticator app')
    await wrapper.get('#totp').setValue('000000')
    await wrapper.get('[data-testid="totp-form"]').trigger('submit')
    await settle()
    expect(wrapper.get('[role="alert"]').text()).toContain('That code did not work')
    expect(wrapper.find('[data-testid="totp-secret"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="end-sessions-offer"]').exists()).toBe(false)
  })

  test('is removed, after which the page offers to end the other sessions', async () => {
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: 10 }))
    page.answer('getFactors', factorsWith())
    page.answer('removeTotp', undefined)
    page.answer('endOtherSessions', undefined)
    const wrapper = await start(page)
    await click(wrapper, 'Remove authenticator app')
    expect(page.called('removeTotp')).toHaveLength(1)
    expect(wrapper.get('[data-testid="totp-status"]').text()).toContain('No authenticator app')

    await click(wrapper, 'Sign out everywhere else')
    expect(page.called('endOtherSessions')).toHaveLength(1)
    expect(wrapper.find('[data-testid="end-sessions-offer"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="notice"]').text()).toContain('other sessions are ended')
    expect(wrapper.get('[data-testid="notice"]').attributes('role')).toBe('status')
    await settle()
    expect(wrapper.find('[data-testid="notice"]').exists()).toBe(true)
  })

  test('a login that is too old leads to a fresh one', async () => {
    const page = await signedIn('/', factorsWith({ totp: true }))
    page.answer('removeTotp', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, 'Remove authenticator app')
    expect(wrapper.get('[role="alert"]').text()).toContain('sign in again')
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo('/#authenticator'))
    expect(wrapper.find('[data-testid="end-sessions-offer"]').exists()).toBe(false)
  })

  test('the last factor the policy asks for stays, and the page says to add another first', async () => {
    const page = await signedIn('/', factorsWith({ totp: true }))
    page.answer('removeTotp', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'Remove authenticator app')
    expect(wrapper.get('[role="alert"]').text()).toContain('Add another one first')
    expect(wrapper.get('[data-testid="totp-status"]').text()).toContain('An authenticator app is set up')
    expect(wrapper.find('[data-testid="end-sessions-offer"]').exists()).toBe(false)
  })
})

describe('passkeys', () => {
  const answered = {
    type: 'public-key',
    rawId: new Uint8Array([1]).buffer,
    response: { attestationObject: new Uint8Array([2]).buffer, clientDataJSON: new Uint8Array([3]).buffer },
  }

  const PASSKEY_OPTIONS = {
    challenge: 'AQ',
    rpId: 'acme.idp.test',
    userHandle: 'Ag',
    algorithms: [-7],
    excludeCredentials: [],
    residentKey: 'required',
    userVerification: 'required',
    attestation: 'none',
  }

  test('one of a user without an email is named by the username', async () => {
    let asked: CredentialCreationOptions | undefined
    const credentials = {
      create: async (options: CredentialCreationOptions) => {
        asked = options
        return answered
      },
    } as unknown as CredentialsContainer
    const page = await consoleAt('/', { credentials })
    page.answer('getFactors', factorsWith())
    page.answer('getSessions', { ...sessionsOf(), email: null, username: '0042' })
    page.answer('beginPasskey', PASSKEY_OPTIONS)
    page.answer('addPasskey', { recoveryCodes: [] })
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="account-email"]').text()).toBe('0042')

    await click(wrapper, 'Add a passkey')
    expect(asked?.publicKey?.user.name).toBe('0042')
  })

  test('are listed with their dates, and one is added with the email as its name', async () => {
    let asked: CredentialCreationOptions | undefined
    const credentials = {
      create: async (options: CredentialCreationOptions) => {
        asked = options
        return answered
      },
    } as unknown as CredentialsContainer
    const page = await signedIn('/', factorsWith({ passkeys: [PASSKEY] }), { credentials })
    page.answer('beginPasskey', PASSKEY_OPTIONS)
    page.answer('addPasskey', { recoveryCodes: [] })
    const wrapper = await start(page)
    expect(wrapper.findAll('[data-testid="passkey"]')).toHaveLength(1)
    expect(wrapper.get('[data-testid="passkey"]').text()).toContain('never used')
    expect(wrapper.get('[data-testid="passkey"]').text()).toContain('synced')

    await click(wrapper, 'Add a passkey')
    expect(asked?.publicKey?.user.name).toBe(EMAIL)
    expect(page.called('addPasskey')[0]?.args).toEqual([{ attestationObject: 'Ag', clientDataJson: 'Aw' }])
    expect(shownCodes()).toEqual([])
    expect(offerOf(wrapper)).toBe(consoleEn['passkeys.title'])
    await click(wrapper, 'Not now')
    expect(wrapper.find('[data-testid="end-sessions-offer"]').exists()).toBe(false)
  })

  test('a passkey the browser does not create adds nothing', async () => {
    const credentials = {
      create: async () => {
        throw new DOMException('cancelled', 'NotAllowedError')
      },
    } as unknown as CredentialsContainer
    const page = await signedIn('/', factorsWith(), { credentials })
    page.answer('beginPasskey', PASSKEY_OPTIONS)
    const wrapper = await start(page)
    await click(wrapper, 'Add a passkey')
    expect(page.called('addPasskey')).toHaveLength(0)
    expect(wrapper.get('[role="alert"]').text()).toContain('did not create a passkey')
  })

  test('one is removed by its id', async () => {
    const page = await signedIn('/', factorsWith({ passkeys: [PASSKEY] }))
    page.answer('getFactors', factorsWith())
    page.answer('removePasskey', undefined)
    const wrapper = await start(page)
    await click(wrapper, 'Remove')
    expect(page.called('removePasskey')[0]?.args).toEqual([PASSKEY.id])
    expect(wrapper.find('[data-testid="no-passkeys"]').exists()).toBe(true)
  })

  test('the last one the policy asks for stays, and the page says to add another first', async () => {
    const page = await signedIn('/', factorsWith({ passkeys: [PASSKEY] }))
    page.answer('removePasskey', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'Remove')
    expect(wrapper.get('[role="alert"]').text()).toContain('Add another one first')
    expect(wrapper.findAll('[data-testid="passkey"]')).toHaveLength(1)
  })

  test('a browser without passkeys is told so', async () => {
    const wrapper = await start(await signedIn())
    expect(hasButton(wrapper, 'Add a passkey')).toBe(false)
    expect(wrapper.text()).toContain('cannot create passkeys')
  })
})

describe('another device', () => {
  const ISSUED = { token: 'device-token', code: 'ABCDE-FGHIJ', expiresAt: '2026-11-03T09:10:00Z' }

  test('gets a QR code with the link and a code to type, which go once the user is done, and the passkeys are read anew', async () => {
    const page = await signedIn()
    page.answer('getFactors', factorsWith({ passkeys: [PASSKEY] }))
    page.answer('issueDeviceCode', ISSUED)
    const wrapper = await start(page)
    expect(wrapper.find('[data-testid="new-device"]').exists()).toBe(false)

    await click(wrapper, consoleEn['newDevice.add'])
    const qr = wrapper.get('[data-testid="new-device"] [data-testid="qr-code"]')
    expect(qr.attributes('aria-label')).toBe(consoleEn['newDevice.qrCode'])
    expect(qr.get('path').attributes('d')).toBe(qrModules('https://acme.idp.test/add-device#token=device-token').path)
    expect(wrapper.get('[data-testid="device-code"]').text()).toBe('ABCDE-FGHIJ')
    expect(wrapper.get('[data-testid="new-device"]').text()).toContain('acme.idp.test/add-device')
    expect(wrapper.text()).not.toContain('device-token')

    await click(wrapper, consoleEn['newDevice.done'])
    expect(wrapper.find('[data-testid="new-device"]').exists()).toBe(false)
    expect(wrapper.findAll('[data-testid="passkey"]')).toHaveLength(1)
  })

  test('asks to sign in again when the login is old', async () => {
    const page = await signedIn()
    page.answer('issueDeviceCode', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, consoleEn['newDevice.add'])
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo('/#new-device'))
    expect(wrapper.find('[data-testid="new-device"]').exists()).toBe(false)
  })
})

describe('recovery codes', () => {
  test('are renewed once the user knows that the ones before stop working, and stay on screen until saved', async () => {
    const scrolled = vi.spyOn(HTMLElement.prototype, 'scrollIntoView')
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: 3 }))
    page.answer('getFactors', factorsWith({ totp: true, recoveryCodesLeft: 10 }))
    page.answer('renewRecoveryCodes', { recoveryCodes: ['new-1', 'new-2'] })
    page.answer('endOtherSessions', undefined)
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="recovery-codes-left"]').text()).toContain('3')
    button(wrapper, 'Get new recovery codes').element.focus()
    await click(wrapper, 'Get new recovery codes')
    expect(inBody('[role="alertdialog"]')[0]?.textContent).toContain(consoleEn['recovery.renewConsequence'])
    expect(page.called('renewRecoveryCodes')).toHaveLength(0)

    await clickInBody('Get new codes')
    expect(inBody('[role="alertdialog"]')).toEqual([])
    expect(shownCodes()).toEqual(['new-1', 'new-2'])
    expect(wrapper.get('[data-testid="recovery-codes-left"]').text()).toContain('10')

    document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
    await settle()
    expect(shownCodes()).toEqual(['new-1', 'new-2'])

    await clickInBody('I have saved them')
    expect(shownCodes()).toEqual([])
    expect(document.activeElement).toBe(button(wrapper, 'Get new recovery codes').element)
    expect(offerOf(wrapper)).toBe(consoleEn['recovery.title'])
    expect(wrapper.get('[data-testid="end-sessions-offer"]').text()).toContain(consoleEn['offer.codesText'])
    expect(scrolled).toHaveBeenCalledExactlyOnceWith({ block: 'nearest' })

    await click(wrapper, 'Sign out everywhere else')
    expect(page.called('endOtherSessions')).toHaveLength(1)
    expect(wrapper.get('[data-testid="notice"]').text()).toBe(consoleEn['notice.sessionsEnded'])
    scrolled.mockRestore()
  })

  test('stay as they are when the user cancels', async () => {
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: 3 }))
    const wrapper = await start(page)
    await click(wrapper, 'Get new recovery codes')
    await clickInBody('Cancel')
    expect(page.called('renewRecoveryCodes')).toHaveLength(0)
    expect(shownCodes()).toEqual([])
  })

  test('are renewed without a question when none is left', async () => {
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: 0 }))
    page.answer('renewRecoveryCodes', { recoveryCodes: ['new-1'] })
    await click(await start(page), 'Get new recovery codes')
    expect(shownCodes()).toEqual(['new-1'])
  })

  test.each([0, 3])('with %i left, a login that is too old leads to a fresh one and shows no codes', async (left) => {
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: left }))
    page.answer('renewRecoveryCodes', refused(403, 'reauthentication_required'))
    await click(await start(page), 'Get new recovery codes')
    if (left > 0) await clickInBody('Get new codes')
    expect(inBody('[role="alert"] a').map((it) => it.getAttribute('href'))).toEqual([freshLoginTo('/#recovery-codes')])
    expect(shownCodes()).toEqual([])
  })

  test('are not offered without a second factor', async () => {
    const wrapper = await start(await signedIn())
    expect(hasButton(wrapper, 'Get new recovery codes')).toBe(false)
  })
})

describe('sessions', () => {
  const endOthersDialog = () => document.querySelector('[role="alertdialog"]')

  test('are listed with this browser marked, which ends only by signing out, and one other ends by its id from its menu', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', sessionsOf('other'), sessionsOf())
    page.answer('endSession', undefined)
    const wrapper = await start(page)
    expect(wrapper.get('h1').text()).toBe('Sessions')
    expect(wrapper.get('table caption').text()).toBe('Signed-in browsers')
    const sessions = wrapper.findAll('[data-testid="session"]')
    expect(sessions.map((it) => it.attributes('data-current'))).toEqual(['true', 'false'])
    expect(sessions[0]?.text()).toContain('This browser')
    expect(sessions[0]?.text()).toContain('192.0.2.1')
    expect(sessions[0]?.find('button').exists()).toBe(false)
    expect(sessions[1]?.text()).toContain('Browser other')
    expect(sessions[1]?.text()).toContain('Unknown address')

    await chooseFrom('Actions for Browser other', 'End session')
    expect(page.called('endSession')[0]?.args).toEqual(['other'])
    expect(wrapper.findAll('[data-testid="session"]')).toHaveLength(1)
    expect(hasButton(wrapper, 'Sign out everywhere else')).toBe(false)
    await vi.waitFor(() => expect(document.activeElement).toBe(wrapper.get('h1').element))
  })

  test('are cards on a phone, with the same marks and menus', async () => {
    const page = await consoleAt('/sessions', { width: 390 })
    page.answer('getSessions', sessionsOf('other'))
    const wrapper = await start(page)
    expect(wrapper.find('table').exists()).toBe(false)
    const sessions = wrapper.findAll('li[data-testid="session"]')
    expect(sessions.map((it) => it.attributes('data-current'))).toEqual(['true', 'false'])
    expect(sessions[1]?.get('button[aria-haspopup="menu"]').attributes('aria-label')).toBe('Actions for Browser other')
  })

  test('the other ones end at once after a confirmation in the danger zone', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', sessionsOf('one', 'two'), sessionsOf())
    page.answer('endOtherSessions', undefined)
    const wrapper = await start(page)
    expect(wrapper.findAll('[data-testid="session"]')).toHaveLength(3)
    expect(wrapper.text()).toContain('Danger zone')

    await click(wrapper, 'Sign out everywhere else')
    expect(page.called('endOtherSessions')).toHaveLength(0)
    expect(endOthersDialog()?.textContent).toContain('The 2 other browsers signed in to your account are signed out')

    bodyButton('End the other sessions')?.click()
    await settle()
    expect(page.called('endOtherSessions')).toHaveLength(1)
    expect(endOthersDialog()).toBeNull()
    expect(wrapper.findAll('[data-testid="session"]')).toHaveLength(1)
    expect(hasButton(wrapper, 'Sign out everywhere else')).toBe(false)
    await new Promise((resolve) => setTimeout(resolve))
    expect(document.activeElement).toBe(wrapper.get('h1').element)
  })

  test('a session that signs in meanwhile keeps the danger zone, and the focus goes back to its button', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', sessionsOf('one', 'two'), sessionsOf('three'))
    page.answer('endOtherSessions', undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Sign out everywhere else')
    bodyButton('End the other sessions')?.click()
    await settle()
    expect(page.called('endOtherSessions')).toHaveLength(1)
    expect(endOthersDialog()).toBeNull()
    expect(wrapper.findAll('[data-testid="session"]')).toHaveLength(2)
    await new Promise((resolve) => setTimeout(resolve))
    expect(document.activeElement).toBe(button(wrapper, 'Sign out everywhere else').element)
  })

  test('cancelling the confirmation ends nothing', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', sessionsOf('one'))
    const wrapper = await start(page)
    await click(wrapper, 'Sign out everywhere else')
    expect(endOthersDialog()?.textContent).toContain('The other browser signed in to your account is signed out')
    bodyButton('Cancel')?.click()
    await settle()
    expect(endOthersDialog()).toBeNull()
    expect(page.called('endOtherSessions')).toHaveLength(0)
    expect(wrapper.findAll('[data-testid="session"]')).toHaveLength(2)
  })

  test('a failure to end the other ones is shown in the confirmation, which stays open, and keeps the sessions', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', sessionsOf('one'))
    page.answer('endOtherSessions', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, 'Sign out everywhere else')
    bodyButton('End the other sessions')?.click()
    await settle()
    expect(page.called('endOtherSessions')).toHaveLength(1)
    const alert = endOthersDialog()?.querySelector('[role="alert"]')
    expect(alert?.textContent).toContain('sign in again')
    expect(alert?.querySelector('a')?.getAttribute('href')).toBe(freshLoginTo('/sessions#danger'))
    expect(wrapper.findAll('[data-testid="session"]')).toHaveLength(2)
  })

  test('ending one after an old login asks for a fresh one', async () => {
    const page = await signedIn('/sessions')
    page.answer('endSession', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await chooseFrom('Actions for Browser other', 'End session')
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo('/sessions'))
    expect(wrapper.findAll('[data-testid="session"]')).toHaveLength(2)
  })

  test('without other sessions offer no danger zone', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', sessionsOf())
    const wrapper = await start(page)
    expect(wrapper.text()).not.toContain('Danger zone')
    expect(inBody('button[aria-haspopup="menu"]').map((it) => it.getAttribute('aria-label'))).toEqual(['Account menu'])
  })
})

describe('logout', () => {
  test('ends the session and forgets the account: the cache, the codes shown once and every offer', async () => {
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: 1 }))
    page.answer('renewRecoveryCodes', { recoveryCodes: ['secret-code'] })
    page.answer('logout', undefined)
    const wrapper = await start(page)
    await click(wrapper, 'Get new recovery codes')
    await clickInBody('Get new codes')
    expect(document.body.textContent).toContain('secret-code')

    await signOut()
    expect(page.called('logout')).toHaveLength(1)
    expect(page.router.currentRoute.value.name).toBe('signed-out')
    expect(wrapper.get('[data-testid="signed-out"]').text()).toContain('You are signed out')
    expect(page.queries.getQueryCache().getAll()).toEqual([])
    const store = page.pinia.state.value['account']
    expect(store).toMatchObject({ recoveryCodes: [], changedFactor: null, sessionsEnded: false, signedOut: 'done' })
    expect(wrapper.text()).not.toContain(EMAIL)
    expect(document.body.textContent).not.toContain('secret-code')
  })

  test('forgets the account also when the server cannot be reached, and says that the session may live on', async () => {
    const page = await signedIn('/sessions')
    page.answer('logout', new TypeError('Failed to fetch'), undefined)
    const wrapper = await start(page)
    await signOut()
    expect(page.queries.getQueryCache().getAll()).toEqual([])
    expect(wrapper.get('[data-testid="signed-out-unconfirmed"]').text()).toContain('did not confirm')
    expect(wrapper.text()).not.toContain(EMAIL)

    await click(wrapper, 'Sign out again')
    expect(page.called('logout')).toHaveLength(2)
    expect(wrapper.find('[data-testid="signed-out"]').exists()).toBe(true)
  })

  test('a refusal of the server counts as unconfirmed too', async () => {
    const page = await signedIn('/')
    page.answer('logout', refused(403))
    const wrapper = await start(page)
    await signOut()
    expect(wrapper.find('[data-testid="signed-out-unconfirmed"]').exists()).toBe(true)
    expect(page.queries.getQueryCache().getAll()).toEqual([])
  })
})

describe('the language', () => {
  test('is the first one of the browser that the console speaks, with <html lang>, and detecting it writes nothing', async () => {
    const page = await signedIn('/', factorsWith(), { languages: ['ja-JP', 'en'] })
    const wrapper = await start(page)
    page.release.observe('1.1.0')
    await settle()
    expect(wrapper.get('[data-testid="update-banner"]').text()).toBe('新しいバージョンがあります。次のページに移動すると読み込まれます。')
    expect(document.documentElement.lang).toBe('ja')
    expect(page.browser.stored).toEqual(new Map())
  })

  test('is English in tests', async () => {
    const page = await signedIn('/')
    await start(page)
    expect(document.documentElement.lang).toBe('en')
    expect(page.i18n.locale.value).toBe('en')
  })

  test('names the tab in the language of the page and follows a pick', async () => {
    document.title = ''
    const page = await signedIn('/', factorsWith(), { languages: ['ru-RU'] })
    await start(page)
    expect(document.title).toBe('Ваш аккаунт')
    await chooseFrom('Меню аккаунта', '日本語')
    expect(document.title).toBe('アカウント')
    await chooseFrom('アカウントメニュー', 'English')
    expect(document.title).toBe(consoleEn['shell.title'])
  })
})

describe('the account pages in another language', () => {
  test('show the sign-in methods in Japanese, counts included, with the navigation and the menu', async () => {
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: 7 }), { languages: ['ja'] })
    const wrapper = await start(page)
    expect(wrapper.get('h1').text()).toBe('サインイン方法')
    expect(wrapper.findAll('h2').map((it) => it.text())).toEqual(['パスワード', '認証アプリ', 'パスキー', '別のデバイス', 'リカバリーコード'])
    expect(wrapper.get('[data-testid="totp-status"]').text()).toBe('認証アプリは設定済みです。')
    expect(wrapper.get('[data-testid="recovery-codes-left"]').text()).toBe('リカバリーコードは残り 7 個です。')
    expect(wrapper.get('label[for="current-password"]').text()).toBe('現在のパスワード')
    expect(wrapper.get('nav').findAll('a').map((it) => it.text())).toEqual(['サインイン方法', 'セッション'])
    expect(wrapper.find('button[aria-label="アカウントメニュー"]').exists()).toBe(true)
  })

  test('show the sessions in Japanese, with the dates in its format', async () => {
    const page = await signedIn('/sessions', factorsWith(), { languages: ['ja'] })
    const wrapper = await start(page)
    expect(wrapper.get('h1').text()).toBe('セッション')
    expect(wrapper.findAll('th').map((it) => it.text())).toEqual(['ブラウザー', 'IP アドレス', 'サインイン', '最終アクセス', '操作'])
    const date = new Intl.DateTimeFormat('ja', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date('2026-11-03T08:00:00Z'))
    expect(wrapper.get('[data-testid="session"][data-current="true"]').text()).toContain(date)
    expect(wrapper.get('[data-testid="session"][data-current="true"]').text()).toContain('このブラウザー')
    expect(wrapper.text()).toContain('危険な操作')
  })

  test('show a refusal in Russian, with the plural of the count', async () => {
    const page = await signedIn('/', factorsWith({ totp: true, recoveryCodesLeft: 3 }), { languages: ['ru-RU'] })
    page.answer('removeTotp', refused(422))
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="recovery-codes-left"]').text()).toBe('Осталось 3 кода восстановления.')
    await click(wrapper, 'Удалить приложение-аутентификатор')
    expect(wrapper.get('[role="alert"]').text()).toBe('Ваша организация требует такой способ входа. Сначала добавьте другой, затем удалите этот.')
  })

  test('change to the language picked in the account menu, which is kept', async () => {
    const page = await signedIn('/')
    const wrapper = await start(page)
    await chooseFrom('Account menu', '日本語')
    expect(wrapper.get('h1').text()).toBe('サインイン方法')
    expect(document.documentElement.lang).toBe('ja')
    expect(page.browser.stored).toEqual(new Map([['__Host-locale', 'ja']]))
    expect(page.called('logout')).toHaveLength(0)
  })
})

describe('a new release', () => {
  test('shows a banner and loads with the next page, not in the middle of a form', async () => {
    const page = await signedIn('/')
    const wrapper = await start(page)
    await wrapper.get('#current-password').setValue('typed')
    page.release.observe('1.1.0')
    await settle()
    expect(wrapper.get('[data-testid="update-banner"]').text()).toContain('next page')
    expect(page.browser.assigned).toEqual([])
    expect((wrapper.get('#current-password').element as HTMLInputElement).value).toBe('typed')

    await wrapper.findAll('a').find((it) => it.text() === 'Sessions')?.trigger('click')
    await settle()
    expect(page.browser.assigned).toEqual(['/console/sessions'])
    expect(page.router.currentRoute.value.name).toBe('home')
  })

  test('that the server requires asks for a reload and keeps the form', async () => {
    const page = await signedIn('/')
    const wrapper = await start(page)
    await wrapper.get('#current-password').setValue('typed')
    page.release.upgradeRequired()
    await settle()
    await button(wrapper, 'Reload').trigger('click')
    expect(page.browser.reloads).toBe(1)
    expect((wrapper.get('#current-password').element as HTMLInputElement).value).toBe('typed')
  })
})
