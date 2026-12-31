import type { Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { host } from './support/domain'
import {
  ACME,
  acceptInvitation,
  ALICE,
  atConsole,
  BOB,
  CAROL,
  CONSOLE,
  enterLogin,
  enterPassword,
  enterTotp,
  expectLocalStorage,
  expectSessionStorage,
  fitsWidth,
  GLOBEX,
  INVITEE,
  NARROW,
  newBrowser,
  newPassword,
  PASSKEY_USER,
  paste,
  saveRecoveryCodes,
  sessionCookie,
  signOut,
  SP_WHOAMI,
} from './support/login'
import { expectAccessible } from './support/axe'
import { linkFromMail, mailIds } from './support/mail'
import { virtualAuthenticator } from './support/passkey'
import { expect, test } from './support/test'
import { freshTotp } from './support/totp'

const FLOW_URL = /\/login\/\?flow=([0-9a-f-]{36})$/

interface Whoami {
  nameId: string | null
  attributes: object | null
}

test.describe('login through an SP', () => {
  test('a password and a TOTP code lead back to the SP, which receives the user', async ({ page }) => {
    await page.goto(SP_WHOAMI)
    await expect(page).toHaveURL(new RegExp(`^${ACME}/login/\\?flow=[0-9a-f-]{36}$`))

    await enterLogin(page, ALICE.login)
    await enterPassword(page, 'not-the-password')
    await expect(page.getByRole('alert')).toContainText('did not work')
    await expect(page.getByLabel('Password')).toBeVisible()

    await enterPassword(page, ALICE.password)
    await enterTotp(page, ALICE)

    await page.waitForURL(SP_WHOAMI)
    const said = JSON.parse((await page.locator('body').innerText()).trim()) as Whoami
    expect(said.nameId).toBeTruthy()
    expect(Object.values(said.attributes ?? {}).flat()).toContain(ALICE.login)
  })

  test('a device that can keep a passkey is offered one after the code, declining it leads on to the SP, and a logout does not bring it back', async ({ page }) => {
    const wide = page.viewportSize()
    await page.setViewportSize(NARROW)
    await virtualAuthenticator(page)
    await page.goto(SP_WHOAMI)
    await enterLogin(page, ALICE.login)
    await enterPassword(page, ALICE.password)
    await enterTotp(page, ALICE)
    await expect(page.getByRole('heading', { name: 'Add a passkey to this device' })).toBeVisible()
    await expect(page.getByTestId('flow-login')).toHaveText(ALICE.login)
    await fitsWidth(page)
    await expectAccessible(page)

    await page.getByRole('button', { name: 'Not now' }).click()
    await page.waitForURL(SP_WHOAMI)
    expect((JSON.parse((await page.locator('body').innerText()).trim()) as Whoami).nameId).toBeTruthy()

    if (wide) await page.setViewportSize(wide)
    await page.goto(`${ACME}/console/`)
    await atConsole(page, ALICE.login)
    await signOut(page)
    expect(await page.evaluate(() => Object.keys(localStorage))).toEqual([])
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, ALICE.login)
    await enterPassword(page, ALICE.password)
    await enterTotp(page, ALICE)
    await atConsole(page, ALICE.login)
  })

  test('a user who is not assigned to the SP proves every factor and is still refused there', async ({ page }) => {
    await page.goto(SP_WHOAMI)
    await enterLogin(page, BOB.login)
    await enterPassword(page, BOB.password)
    const [refusal] = await Promise.all([
      page.waitForResponse((it) => it.url().startsWith(`${ACME}/saml/resume/`)),
      enterTotp(page, BOB),
    ])
    expect(refusal.status()).toBe(303)
    await page.waitForURL(new RegExp(`^${ACME}/login/no-access\\?`))
    await expect(page.getByTestId('refusal')).toContainText(BOB.login)
    await expectAccessible(page)
    expect(page.url()).not.toContain(host('sp'))
  })
})

/** Everything a script of the origin can read back, the cookies it may see included. */
async function readableStorage(page: Page) {
  return page.evaluate(async () => ({
    local: Object.entries(localStorage),
    session: Object.entries(sessionStorage),
    databases: (await indexedDB.databases()).map((it) => it.name),
    caches: await caches.keys(),
    cookies: document.cookie.split('; ').filter(Boolean),
  }))
}

test.describe('the browser of a user', () => {
  test('keeps nothing sensitive in its storage and loads no script from another party', async ({ page, context }) => {
    const foreign: string[] = []
    page.on('request', (request) => {
      if (new URL(request.url()).origin !== ACME) foreign.push(request.url())
    })
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, BOB.login)
    await enterPassword(page, BOB.password)
    await expect(page.getByLabel('Code from your authenticator app')).toBeVisible()
    const midway = await readableStorage(page)
    const scripts = await page.locator('script').evaluateAll((all) => all.map((it) => (it as HTMLScriptElement).src))
    expect(scripts.length).toBeGreaterThan(0)
    expect(scripts.filter((src) => !src.startsWith(`${ACME}/login/assets/`))).toEqual([])
    await enterTotp(page, BOB)
    await page.waitForURL(`${ACME}/console/`)
    const signedIn = await readableStorage(page)

    for (const stored of [midway, signedIn]) {
      expectLocalStorage(stored.local, null)
      expectSessionStorage(stored.session)
      expect(stored.databases).toEqual([])
      expect(stored.caches).toEqual([])
      expect(JSON.stringify(stored)).not.toContain(BOB.password)
    }
    expect(midway.cookies).toEqual([])
    expect(signedIn.cookies.map((it) => it.split('=')[0])).toEqual(['__Host-csrf'])
    const cookies = await context.cookies(ACME)
    expect(cookies.filter((it) => !it.httpOnly).map((it) => it.name)).toEqual(['__Host-csrf'])
    expect(cookies.map((it) => it.name)).toContain('__Host-session')
    expect(foreign).toEqual([])
  })
})

test.describe('a phone of 360px', () => {
  test('shows every page of the sign-in without sideways scrolling', async ({ page }) => {
    await page.setViewportSize(NARROW)
    await page.goto(`${ACME}/login/`)
    await expect(page.getByLabel('Email or username')).toBeVisible()
    await fitsWidth(page)
    await enterLogin(page, ALICE.login)
    await enterPassword(page, ALICE.password)
    await expect(page.getByLabel('Code from your authenticator app')).toBeVisible()
    await fitsWidth(page)

    await page.goto(`${ACME}/login/?flow=${randomUUID()}`)
    await expect(page.getByTestId(/^flow-(expired|failed)$/)).toBeVisible()
    await fitsWidth(page)

    await page.goto(`${ACME}/login/forgot-password`)
    await expect(page.getByRole('heading', { name: 'Reset your password' })).toBeVisible()
    await fitsWidth(page)

    await page.goto(`${ACME}/reset-password#token=${randomUUID()}`)
    await expect(page.locator('#new-password-hint')).toBeVisible()
    await fitsWidth(page)

    await page.goto(`${ACME}/confirm-email#token=${randomUUID()}`)
    await expect(page.getByRole('heading', { name: 'Confirm your new email address' })).toBeVisible()
    await fitsWidth(page)

    await page.goto(`${ACME}/invite`)
    await expect(page.getByRole('alert')).toBeVisible()
    await fitsWidth(page)
  })
})

test.describe('the language of the login', () => {
  test('follows the browser until the user picks one, which is the only thing stored and outlasts a reload', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.getByRole('heading', { name: 'Sign in' })).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('lang', 'en')
    expectLocalStorage(await page.evaluate(() => Object.entries(localStorage)), null)

    await page.getByLabel('Language').selectOption('ru')
    await expect(page.getByRole('heading', { name: 'Вход' })).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('lang', 'ru')
    expectLocalStorage(await page.evaluate(() => Object.entries(localStorage)), 'ru')

    await page.reload()
    await expect(page.getByLabel('Почта или логин')).toBeVisible()
    await page.getByLabel('Язык').selectOption('en')
    await expect(page.getByLabel('Email or username')).toBeVisible()
  })
})

test.describe.serial('an invited user', () => {
  const firstPassword = newPassword()
  const changed = newPassword()
  let secret = ''

  test('the link of the invitation sets the first password and works once', async ({ page, request }) => {
    await page.setViewportSize(NARROW)
    const link = await linkFromMail(request, { to: INVITEE, subject: 'You are invited', path: '/invite' })
    await page.goto(link)
    await expect(page.getByRole('heading', { name: 'Accept your invitation' })).toBeVisible()
    expect(page.url()).toBe(`${ACME}/invite`)
    await expect(page.locator('#new-password-hint')).toContainText('15 or more is recommended')
    await fitsWidth(page)
    await expect(page.getByLabel('New password')).toHaveAttribute('type', 'password')

    await paste(page, 'New password', firstPassword)
    await page.getByRole('button', { name: 'Set password' }).click()
    await expect(page.getByRole('button', { name: 'Set up an authenticator app' })).toBeVisible()
    await expect(page).toHaveURL(new RegExp(`^${ACME}/login/\\?flow=[0-9a-f-]{36}$`))

    await page.goto(link)
    await page.getByLabel('New password').fill(newPassword())
    await page.getByRole('button', { name: 'Set password' }).click()
    await expect(page.getByRole('alert')).toContainText('expired or was already used')
  })

  test('a direct login sets up the second factor the policy asks for and opens a session', async ({ page, context }) => {
    await page.setViewportSize(NARROW)
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, INVITEE)
    await expect(page.getByTestId('flow-login')).toHaveText(INVITEE)
    await fitsWidth(page)
    await enterPassword(page, firstPassword)
    await page.getByRole('button', { name: 'Set up an authenticator app' }).click()
    await expect(page.getByTestId('qr-code')).toBeVisible()
    await fitsWidth(page)
    secret = (await page.getByTestId('totp-secret').innerText()).replace(/\s/g, '')
    await page.getByLabel('Code from your authenticator app').fill(await freshTotp(secret))
    await page.getByRole('button', { name: 'Confirm' }).click()
    await expect(page.getByTestId('recovery-codes').locator('li').first()).toBeVisible()
    await fitsWidth(page)
    expect(await sessionCookie(context)).toBeUndefined()

    await page.getByRole('button', { name: 'I have saved them' }).click()
    await page.waitForURL(`${ACME}/console/`)
    expect(await sessionCookie(context)).toMatchObject({ httpOnly: true, secure: true, sameSite: 'Lax' })
  })

  test('a forgotten password is replaced through the link from the mail', async ({ page, request, context }) => {
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, INVITEE)
    await page.getByRole('link', { name: 'Forgot your password?' }).click()
    await expect(page).toHaveURL(`${ACME}/login/forgot-password`)
    const earlier = await mailIds(request, INVITEE, 'Reset your')
    await page.getByLabel('Email or username').fill(INVITEE)
    await page.getByRole('button', { name: 'Send link' }).click()
    await expect(page.getByTestId('reset-requested')).toBeVisible()

    const link = await linkFromMail(request, { to: INVITEE, subject: 'Reset your', path: '/reset-password', skip: earlier })
    await page.goto(link)
    expect(page.url()).toBe(`${ACME}/reset-password`)
    await expect(page.locator('#new-password-hint')).toContainText('15 or more is recommended')
    await page.getByLabel('New password').fill(changed)
    await page.getByRole('button', { name: 'Set password' }).click()
    await expect(page.getByTestId('password-changed')).toBeVisible()

    await page.getByRole('link', { name: 'Sign in' }).click()
    await enterLogin(page, INVITEE)
    await expect(page.getByLabel('Password')).toHaveAttribute('type', 'password')
    await paste(page, 'Password', changed)
    await page.getByRole('button', { name: 'Sign in' }).click()
    await enterTotp(page, secret)
    await page.waitForURL(`${ACME}/console/`)
    expect(await sessionCookie(context)).toBeDefined()
  })

  test('adds a passkey to a new device at the end of a login, hears of it by mail and signs in with it', async ({ page, request, context }) => {
    const authenticator = await virtualAuthenticator(page)
    const earlier = await mailIds(request, INVITEE, 'A passkey was added')
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, INVITEE)
    await enterPassword(page, changed)
    await enterTotp(page, secret)
    await page.getByRole('button', { name: 'Add a passkey' }).click()
    await atConsole(page, INVITEE)
    await page.goto(`${CONSOLE}security`)
    await expect(page.getByTestId('passkey')).toHaveCount(1)
    expect(await authenticator.passkeys()).toEqual([{ rpId: host('acme'), discoverable: true }])
    await expect.poll(async () => (await mailIds(request, INVITEE, 'A passkey was added')).length, { timeout: 30_000 }).toBe(earlier.length + 1)

    await context.clearCookies()
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, INVITEE)
    await enterPassword(page, changed)
    await expect(page.getByText('scan the QR code with that phone')).toBeVisible()
    await expectAccessible(page)
    await page.getByRole('button', { name: 'Use passkey' }).click()
    await atConsole(page, INVITEE)
  })
})

test.describe('a user with a passkey', () => {
  test('registers it when the policy asks for a second factor, then signs in with it alone or after the password', async ({
    page,
    request,
    context,
  }) => {
    await page.setViewportSize(NARROW)
    const authenticator = await virtualAuthenticator(page)
    const password = await acceptInvitation(page, request, PASSKEY_USER)
    await expect(page.getByRole('button', { name: 'Register a passkey' })).toBeVisible()
    await fitsWidth(page)
    await page.getByRole('button', { name: 'Register a passkey' }).click()
    await saveRecoveryCodes(page)
    await atConsole(page, PASSKEY_USER)
    expect(await authenticator.passkeys()).toEqual([{ rpId: host('acme'), discoverable: true }])

    await context.clearCookies()
    await page.goto(`${ACME}/login/`)
    await page.getByRole('button', { name: 'Sign in with a passkey' }).click()
    await atConsole(page, PASSKEY_USER)
    expect(await sessionCookie(context)).toBeDefined()

    await context.clearCookies()
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, PASSKEY_USER)
    await enterPassword(page, password)
    await expect(page.getByText('Confirm with your passkey.')).toBeVisible()
    await fitsWidth(page)
    await page.getByRole('button', { name: 'Use passkey' }).click()
    await atConsole(page, PASSKEY_USER)
    expect(await sessionCookie(context)).toBeDefined()

    await page.goto(`${GLOBEX}/login/`)
    await page.getByRole('button', { name: 'Sign in with a passkey' }).click()
    await expect(page.getByRole('alert')).toContainText('did not work')
    expect(await sessionCookie(context, GLOBEX)).toBeUndefined()
  })
})

test.describe('a new device', () => {
  test('is added with the code of a device that is signed in, by typing it or by the link, and signs in with a passkey of its own', async ({
    page,
    browser,
  }) => {
    await page.setViewportSize(NARROW)
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, CAROL.login)
    await enterPassword(page, CAROL.password)
    await enterTotp(page, CAROL)
    await atConsole(page, CAROL.login)
    await page.goto(`${CONSOLE}security`)
    const issue = async () => {
      const [response] = await Promise.all([
        page.waitForResponse((it) => it.url().endsWith('/api/account/device-code')),
        page.getByRole('button', { name: 'Add another device' }).click(),
      ])
      return (await response.json()) as { token: string; code: string }
    }

    const typed = await issue()
    await expect(page.getByRole('img', { name: 'QR code of the link for the new device' })).toBeVisible()
    await expect(page.getByTestId('device-code')).toHaveText(typed.code)
    await fitsWidth(page)
    await expectAccessible(page)
    await page.getByRole('button', { name: 'Done' }).click()

    const laptop = await newBrowser(browser)
    await laptop.page.setViewportSize(NARROW)
    const authenticator = await virtualAuthenticator(laptop.page)
    await laptop.page.goto(`${ACME}/add-device`)
    await laptop.page.getByLabel('Email or username').fill(CAROL.login)
    await laptop.page.getByLabel('Code from the other device').fill(typed.code.toLowerCase())
    await fitsWidth(laptop.page)
    await expectAccessible(laptop.page)
    await laptop.page.getByRole('button', { name: 'Create a passkey' }).click()
    await expect(laptop.page.getByTestId('device-added')).toBeVisible()
    expect(await authenticator.passkeys()).toEqual([{ rpId: host('acme'), discoverable: true }])
    expect(await sessionCookie(laptop.context)).toBeUndefined()
    await laptop.page.getByRole('link', { name: 'Sign in' }).click()
    await laptop.page.getByRole('button', { name: 'Sign in with a passkey' }).click()
    await atConsole(laptop.page, CAROL.login)
    await laptop.context.close()

    const scanned = await issue()
    const phone = await newBrowser(browser)
    await virtualAuthenticator(phone.page)
    const link = `${ACME}/add-device#token=${scanned.token}`
    await phone.page.goto(link)
    await expect(phone.page.getByRole('heading', { name: 'Add this device' })).toBeVisible()
    expect(phone.page.url()).toBe(`${ACME}/add-device`)
    await phone.page.getByRole('button', { name: 'Create a passkey' }).click()
    await expect(phone.page.getByTestId('device-added')).toBeVisible()
    await phone.context.close()

    const late = await newBrowser(browser)
    await virtualAuthenticator(late.page)
    await late.page.goto(link)
    await late.page.getByRole('button', { name: 'Create a passkey' }).click()
    await expect(late.page.getByRole('alert')).toContainText('expired or was already used')
    await late.context.close()

    await page.getByRole('button', { name: 'Done' }).click()
    await expect(page.getByTestId('passkey')).not.toHaveCount(0)
    for (let left = await page.getByTestId('passkey').count(); left > 0; left--) {
      await page.getByTestId('passkey').first().getByRole('button').click()
      await expect(page.getByTestId('passkey')).toHaveCount(left - 1)
    }
  })
})

test.describe('two tenants', () => {
  test('share no flow, session or user', async ({ page, context }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page).toHaveURL(FLOW_URL)
    const flow = FLOW_URL.exec(page.url())?.[1] ?? ''
    expect((await page.request.get(`${ACME}/api/flows/${flow}`)).status()).toBe(200)
    expect((await page.request.get(`${GLOBEX}/api/flows/${flow}`)).status()).toBe(410)
    expect((await page.request.get(`${GLOBEX}/api/flows/${randomUUID()}`)).status()).toBe(410)

    await enterLogin(page, ALICE.login)
    await enterPassword(page, ALICE.password)
    await enterTotp(page, ALICE)
    await page.waitForURL(`${ACME}/console/`)
    const session = await sessionCookie(context)
    if (session === undefined) throw new Error('No session at acme')
    await page.goto(`${ACME}/login/`)
    await page.waitForURL(`${ACME}/console/`)

    await context.addCookies([{ name: session.name, value: session.value, url: GLOBEX, secure: true, httpOnly: true, sameSite: 'Lax' }])
    expect(await sessionCookie(context, GLOBEX)).toMatchObject({ value: session.value })
    await page.goto(`${GLOBEX}/login/`)
    await expect(page.getByLabel('Email or username')).toBeVisible()
    await expect(page).toHaveURL(FLOW_URL)

    await enterLogin(page, ALICE.login)
    await enterPassword(page, ALICE.password)
    await expect(page.getByRole('alert')).toContainText('did not work')
  })
})
