import { expect, type APIRequestContext, type Browser, type BrowserContext, type Locator, type Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { host } from './domain'
import { linkFromMail } from './mail'
import { freshTotp } from './totp'

export const ACME = `https://${host('acme')}`
export const CONSOLE = `${ACME}/console/`
export const GLOBEX = `https://${host('globex')}`
export const SP_WHOAMI = `https://${host('sp')}/simplesaml/whoami.php`

/** The fixtures of `acme`, see dev-tools/README.md. */
export const ALICE = { login: 'alice@acme.test', password: 'local-fixture-password-acme', totp: 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP' }
export const CAROL = { login: 'carol@acme.test', password: 'local-fixture-password-acme', totp: 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP' }
export const BOB = { login: 'bob@acme.test', password: 'local-fixture-password-acme', totp: 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP' }

/** Invited anew by `dev-tools/e2e-invitation.sh` before every run, so they start without factors. */
export const INVITEE = 'invitee@acme.test'
export const PASSKEY_USER = 'passkey@acme.test'
export const ACCOUNT_USER = 'account@acme.test'
export const ADMIN_USER = 'admin@acme.test'
/** Mailpit finds an address also inside a longer one, so no address of a fixture ends with another. */
export const SP_ADMIN = 'services@acme.test'
/** Admins of `globex`, which stays on FREE over its user limit, invited anew like the ones of `acme`. */
export const FREE_ADMIN = 'admin@globex.test'
export const FREE_SECOND_ADMIN = 'deputy@globex.test'
/** Admins of `acme` and `globex` for the project `mobile`, and an admin of `acme` for axe. */
export const MOBILE_ADMIN = 'mobile@acme.test'
export const MOBILE_FREE_ADMIN = 'mobile@globex.test'
export const AXE_ADMIN = 'axe@acme.test'
export const DIRECTORY_ADMIN = 'directory@acme.test'
export const IMPORT_ADMIN = 'import@acme.test'
export const PROVISIONING_ADMIN = 'provisioning@acme.test'
export const EXPENSES_ADMIN = 'expenses@acme.test'
export const HANDOVER_ADMIN = 'handover@acme.test'
export const PRINTING_ADMIN = 'printing@acme.test'
export const FLOOR_ADMIN = 'floor@acme.test'

/** The pages keep nothing in local storage, see V14.3.3. */
export function expectLocalStorage(entries: [string, string][]) {
  expect(entries).toEqual([])
}

/** The pages keep a language only once the user picked it, in a cookie that the logout leaves alone. */
export async function expectPickedLanguage(page: Page, picked: 'en' | 'ru' | 'ja' | null) {
  const cookie = (await page.context().cookies(page.url())).find((it) => it.name === '__Host-locale')
  if (picked === null) expect(cookie).toBeUndefined()
  else expect(cookie).toMatchObject({ value: picked, path: '/', secure: true, httpOnly: false, sameSite: 'Lax' })
  expectLocalStorage(await page.evaluate(() => Object.entries(localStorage)))
}

/**
 * Session storage holds nothing but the empty list of scroll positions that vue-router writes on every navigation. It fills the list
 * only for a router with `scrollBehavior`, and then with the paths a user visited, ids included, so the apps set none.
 */
export function expectSessionStorage(entries: [string, string][]) {
  expect(entries.filter(([key, value]) => !(key === 'vue-router:scroll' && value === '{}'))).toEqual([])
}

/** The narrowest phone the pages support. */
/** The page of a user whom a service does not let in. */
export const NO_ACCESS = /\/login\/no-access\?application=/
export const NARROW = { width: 360, height: 760 }

/**
 * Nothing on the page is wider than its viewport, so a phone needs no sideways scrolling. A dialog is fixed to the viewport and
 * never widens the page, so [dialog] names one that must fit as well.
 */
export async function fitsWidth(page: Page, dialog?: Locator) {
  const widths = await page.evaluate(() => ({ content: document.documentElement.scrollWidth, viewport: window.innerWidth }))
  expect(widths.content).toBeLessThanOrEqual(widths.viewport)
  if (dialog === undefined) return
  const box = await dialog.boundingBox()
  expect(box).not.toBeNull()
  expect(box?.x).toBeGreaterThanOrEqual(0)
  expect((box?.x ?? 0) + (box?.width ?? 0)).toBeLessThanOrEqual(widths.viewport)
}

/**
 * Has none of the words the password policy refuses, such as parts of the address or the product name. The addresses of invited users
 * start with `e2e`, which plain hex holds by chance once in 140 passwords.
 */
export const newPassword = () => randomBytes(16).toString('hex').replaceAll('e', 'z')

export async function sessionCookie(context: BrowserContext, origin = ACME) {
  return (await context.cookies(origin)).find((it) => it.name === '__Host-session')
}

/** Opens the invitation from the mail and sets the first password, which leaves the page at the next step of the policy. */
export async function acceptInvitation(page: Page, request: APIRequestContext, contact: string): Promise<string> {
  const password = newPassword()
  await page.goto(await linkFromMail(request, { to: contact, subject: 'You are invited', path: '/invite' }))
  await expect(page.getByRole('heading', { name: 'Accept your invitation' })).toBeVisible()
  await page.getByLabel('New password').fill(password)
  await page.getByRole('button', { name: 'Set password' }).click()
  await expect(page).toHaveURL(/\/login\/\?flow=[0-9a-f-]{36}$/)
  return password
}

/**
 * Waits until the console shows the account. A test that clears the cookies earlier races the console, which sends a browser
 * without a session to the login and so aborts the navigation of the test.
 */
export async function atConsole(page: Page, login: string, origin = ACME) {
  await page.waitForURL(`${origin}/console/`)
  await expect(page.getByTestId('account-email')).toHaveText(login)
  // The last thing the first page reads, of an admin and of anybody else.
  await expect(page.getByTestId(/^(overview-number|totp-status)$/).first()).toBeVisible()
}

/** Signs in at `acme` with the password and the second factor [secondFactor] enters, and waits for the console. */
export async function signIn(page: Page, login: string, password: string, secondFactor: (page: Page) => Promise<void>) {
  await page.goto(`${ACME}/login/`)
  await enterLogin(page, login)
  await enterPassword(page, password)
  await secondFactor(page)
  await atConsole(page, login)
}

/** A browser of its own, without the cookies of the test's page. */
export async function newBrowser(browser: Browser) {
  const context = await browser.newContext()
  return { context, page: await context.newPage() }
}

/**
 * Opens the console without a session and waits until it sends the browser to the login. The console may do that before `load`,
 * which would abort a `goto` that waits for it.
 */
export async function sentToLogin(page: Page, origin = ACME) {
  await page.goto(`${origin}/console/`, { waitUntil: 'commit' })
  await page.waitForURL(/\/login\/(\?flow=[0-9a-f-]{36})?$/)
}

/** Shown once after the first second factor. */
export async function saveRecoveryCodes(page: Page) {
  await expect(page.getByTestId('recovery-codes').locator('li').first()).toBeVisible()
  await page.getByRole('button', { name: 'I have saved them' }).click()
}

/** Sets up TOTP at the step the policy asks for and answers its secret and the recovery codes shown once. */
export async function enrollTotp(page: Page): Promise<{ secret: string; codes: string[] }> {
  await page.getByRole('button', { name: 'Set up an authenticator app' }).click()
  await expect(page.getByRole('img', { name: 'QR code of the key for your authenticator app' })).toBeVisible()
  const secret = (await page.getByTestId('totp-secret').innerText()).replace(/\s/g, '')
  await page.getByLabel('Code from your authenticator app').fill(await freshTotp(secret))
  await page.getByRole('button', { name: 'Confirm' }).click()
  const shown = page.getByTestId('recovery-codes').locator('li')
  await expect(shown.first()).toBeVisible()
  const codes = (await shown.allInnerTexts()).map((it) => it.trim())
  await page.getByRole('button', { name: 'I have saved them' }).click()
  return { secret, codes }
}

/** Types nothing: the text comes from the clipboard, as from a password manager. */
export async function paste(page: Page, label: string, text: string) {
  await page.context().grantPermissions(['clipboard-read', 'clipboard-write'], { origin: ACME })
  await page.evaluate((value) => navigator.clipboard.writeText(value), text)
  const field = page.getByLabel(label, { exact: true })
  await field.focus()
  await page.keyboard.press('ControlOrMeta+V')
  await expect(field).toHaveValue(text)
}

/** The label starts with `Email` in the bundle of the previous release too, which `release.spec.ts` opens. */
export async function enterLogin(page: Page, login: string) {
  await page.getByLabel('Email').fill(login)
  await page.getByRole('button', { name: 'Next' }).click()
}

export async function enterPassword(page: Page, password: string) {
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in' }).click()
}

/** Each code works once, so a test that signs in again takes the next one and waits for no TOTP window. */
export async function enterRecoveryCode(page: Page, code: string) {
  await page.getByRole('button', { name: 'Use a recovery code instead' }).click()
  await page.getByLabel('Recovery code').fill(code)
  await page.getByRole('button', { name: 'Verify' }).click()
}

/** The texts of the TOTP step, which a test of another language passes in its words. */
export interface TotpTexts {
  code: string
  verify: string
}

/**
 * [user] is a fixture, or the secret of a user the test enrolled itself. A code that an earlier run spent in the same 30 seconds is
 * refused, which costs one of the free failures. Then the next one goes in.
 */
export async function enterTotp(page: Page, user: string | { login: string; totp: string }, texts: TotpTexts = { code: 'Code from your authenticator app', verify: 'Verify' }) {
  for (let attempt = 0; attempt < 3; attempt++) {
    await page.getByLabel(texts.code).fill(await (typeof user === 'string' ? freshTotp(user) : freshTotp(user.totp, user.login)))
    const [response] = await Promise.all([
      page.waitForResponse((it) => it.url().endsWith('/totp') && it.request().method() === 'POST'),
      page.getByRole('button', { name: texts.verify }).click(),
    ])
    if (response.ok()) return
    expect(response.status()).toBe(422)
  }
  throw new Error('The TOTP code was refused three times')
}

export async function signOut(page: Page) {
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('menuitem', { name: 'Sign out' }).click()
  await expect(page.getByTestId('signed-out')).toBeVisible()
}
