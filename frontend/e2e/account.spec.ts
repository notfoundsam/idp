import type { Page } from '@playwright/test'
import { host } from './support/domain'
import {
  ACCOUNT_USER,
  acceptInvitation,
  ACME,
  CONSOLE,
  enterLogin,
  enterPassword,
  enterRecoveryCode,
  enterTotp,
  expectLocalStorage,
  expectSessionStorage,
  fitsWidth,
  NARROW,
  newPassword,
  sentToLogin,
  sessionCookie,
  signIn,
  signOut,
} from './support/login'
import { virtualAuthenticator } from './support/passkey'
import { expect, test } from './support/test'
import { freshTotp, totp } from './support/totp'

/** The first page of an admin is the overview, so their own factors have a page of their own. */
const SECURITY = `${CONSOLE}security`
const SECOND_BROWSER = 'Mozilla/5.0 (X11; Linux x86_64) e2e-second-browser'

async function shownCodes(page: Page): Promise<string[]> {
  const codes = page.getByTestId('recovery-codes').locator('li')
  await expect(codes.first()).toBeVisible()
  const shown = await codes.allInnerTexts()
  await page.getByRole('button', { name: 'I have saved them' }).click()
  await expect(page.getByTestId('recovery-codes')).toHaveCount(0)
  return shown.map((it) => it.trim())
}

/** Signing out sits in the account menu, beside the language. */
async function chooseSignOut(page: Page) {
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('menuitem', { name: 'Sign out' }).click()
}

/** One user, invited anew before every run, whose factors the tests change one after another. */
test.describe.serial('the account of a user', () => {
  let password = ''
  let secret = ''
  let codes: string[] = []

  test('manages the password, the TOTP, passkeys and recovery codes', async ({ page, request, context }) => {
    const authenticator = await virtualAuthenticator(page)
    const first = await acceptInvitation(page, request, ACCOUNT_USER)
    await page.getByRole('button', { name: 'Set up an authenticator app' }).click()
    const enrolled = (await page.getByTestId('totp-secret').innerText()).replace(/\s/g, '')
    await page.getByLabel('Code from your authenticator app').fill(await freshTotp(enrolled))
    await page.getByRole('button', { name: 'Confirm' }).click()
    await page.getByRole('button', { name: 'I have saved them' }).click()
    await page.waitForURL(CONSOLE)
    await expect(page.getByTestId('account-email')).toHaveText(ACCOUNT_USER)
    await page.getByRole('link', { name: 'Sign-in methods' }).click()
    await expect(page).toHaveURL(SECURITY)
    await expect(page.getByTestId('totp-status')).toHaveText('An authenticator app is set up.')

    await expect(page.locator('#new-password-hint')).toContainText('15 or more is recommended')
    await expect(page.getByLabel('Current password')).toHaveAttribute('type', 'password')
    await expect(page.getByLabel('New password')).toHaveAttribute('type', 'password')
    await page.getByLabel('Current password').fill(newPassword())
    await page.getByLabel('New password').fill(newPassword())
    await page.getByRole('button', { name: 'Change password' }).click()
    await expect(page.getByRole('alert')).toContainText('The current password is wrong, or the new one was refused')
    password = newPassword()
    await page.getByLabel('Current password').fill(first)
    await page.getByLabel('New password').fill(password)
    await page.getByRole('button', { name: 'Change password' }).click()
    await expect(page.getByTestId('password-changed')).toBeVisible()
    await expect(page.getByLabel('Current password')).toHaveValue('')

    await page.getByRole('button', { name: 'Remove authenticator app' }).click()
    await expect(page.getByRole('alert')).toContainText('Add another one first')
    await expect(page.getByTestId('totp-status')).toHaveText('An authenticator app is set up.')

    await page.getByRole('button', { name: 'Add a passkey' }).click()
    await expect(page.getByTestId('passkey')).toHaveCount(1)
    await expect(page.getByTestId('passkey')).toContainText('never used')
    await expect(page.getByTestId('recovery-codes')).toHaveCount(0)
    expect(await authenticator.passkeys()).toEqual([{ rpId: host('acme'), discoverable: true }])

    await page.getByRole('button', { name: 'Remove authenticator app' }).click()
    await expect(page.getByTestId('totp-status')).toHaveText('No authenticator app is set up.')
    await expect(page.getByTestId('end-sessions-offer')).toBeInViewport()
    await expect(page.getByTestId('recovery-codes-left')).toBeVisible()
    await page.getByRole('button', { name: 'Set up an authenticator app' }).click()
    secret = (await page.getByTestId('totp-secret').innerText()).replace(/\s/g, '')
    expect(secret).not.toBe(enrolled)
    const link = await page.getByRole('link', { name: 'Open in an authenticator app' }).getAttribute('href')
    expect(link).toContain(`otpauth://totp/${encodeURIComponent(`${host('acme')}:${ACCOUNT_USER}`)}?secret=${secret}`)
    await page.getByLabel('Code from your authenticator app').fill(totp(secret, Date.now() - 120_000))
    await page.getByRole('button', { name: 'Confirm' }).click()
    await expect(page.getByRole('alert')).toContainText('That code did not work')
    await page.getByLabel('Code from your authenticator app').fill(await freshTotp(secret))
    await page.getByRole('button', { name: 'Confirm' }).click()
    await expect(page.getByTestId('totp-status')).toHaveText('An authenticator app is set up.')
    await expect(page.getByTestId('recovery-codes')).toHaveCount(0)

    await page.getByRole('button', { name: /^Remove the passkey added / }).click()
    await expect(page.getByTestId('no-passkeys')).toBeVisible()

    await page.getByRole('button', { name: 'Get new recovery codes' }).click()
    const question = page.getByRole('alertdialog', { name: 'Get new recovery codes?' })
    await expect(question).toContainText('The codes you saved before stop working at once')
    await question.getByRole('button', { name: 'Get new codes' }).click()
    const issued = page.getByRole('dialog', { name: 'Your new recovery codes' })
    await expect(issued.getByTestId('recovery-codes')).toBeInViewport()
    await page.keyboard.press('Escape')
    await page.mouse.click(5, 5)
    await expect(issued).toBeVisible()
    await page.context().grantPermissions(['clipboard-read', 'clipboard-write'], { origin: ACME })
    await issued.getByRole('button', { name: 'Copy the codes' }).click()
    await expect(issued.getByRole('status')).toHaveText('Copied.')
    const copied = await page.evaluate(() => navigator.clipboard.readText())
    codes = await shownCodes(page)
    expect(copied.split('\n')).toEqual(codes)
    await expect(page.getByRole('button', { name: 'Get new recovery codes' })).toBeFocused()
    await expect(page.getByTestId('end-sessions-offer')).toContainText('Your old codes no longer work')
    await expect(page.getByTestId('end-sessions-offer')).toBeInViewport({ ratio: 1 })
    expect(codes.length).toBeGreaterThanOrEqual(5)
    await expect(page.getByTestId('recovery-codes-left')).toHaveText(`${codes.length} recovery codes left.`)

    const stored = await page.evaluate(() => ({ local: Object.entries(localStorage), session: Object.entries(sessionStorage) }))
    expectLocalStorage(stored.local, null)
    expectSessionStorage(stored.session.filter(([key]) => key !== 'idp:reloaded-at'))

    await signOut(page)
    expect(await sessionCookie(context)).toBeUndefined()
    await sentToLogin(page)
  })

  test('lists the sessions, marks this one, and ends another one or all others', async ({ page, browser }) => {
    await signIn(page, ACCOUNT_USER, password, (it) => enterTotp(it, secret))
    const other = await browser.newContext({ userAgent: SECOND_BROWSER })
    const second = await other.newPage()
    await signIn(second, ACCOUNT_USER, password, (it) => enterRecoveryCode(it, codes[0] ?? ''))

    await page.getByRole('link', { name: 'Sessions' }).click()
    await expect(page).toHaveURL(`${CONSOLE}sessions`)
    const current = page.locator('[data-testid="session"][data-current="true"]')
    await expect(current).toHaveCount(1)
    await expect(current).toContainText('This browser')
    await expect(current.getByRole('button')).toHaveCount(0)
    const theOther = page.getByTestId('session').filter({ hasText: SECOND_BROWSER })
    await expect(theOther).toHaveCount(1)
    await theOther.getByRole('button', { name: `Actions for ${SECOND_BROWSER}` }).click()
    await page.getByRole('menuitem', { name: 'End session' }).click()
    await expect(theOther).toHaveCount(0)

    await sentToLogin(second)
    await signIn(second, ACCOUNT_USER, password, (it) => enterRecoveryCode(it, codes[1] ?? ''))
    await page.reload()
    await expect(theOther).toHaveCount(1)
    await page.getByRole('button', { name: 'Sign out everywhere else' }).click()
    const confirmation = page.getByRole('alertdialog', { name: 'Sign out everywhere else?' })
    await expect(confirmation).toContainText('The other browser signed in to your account is signed out')
    await confirmation.getByRole('button', { name: 'End the other sessions' }).click()
    await expect(confirmation).toHaveCount(0)
    await expect(page.getByTestId('session')).toHaveCount(1)
    await expect(current).toHaveCount(1)

    await sentToLogin(second)
    await page.reload()
    await expect(page.getByTestId('account-email')).toHaveText(ACCOUNT_USER)
    await other.close()
  })

  test('a fresh login that the console asks for proves every factor again and leads back to it', async ({ page }) => {
    await signIn(page, ACCOUNT_USER, password, (it) => enterRecoveryCode(it, codes[2] ?? ''))
    await page.goto(`${ACME}/login/?reauthenticate`)
    await expect(page.getByLabel('Email or username')).toBeVisible()
    await enterLogin(page, ACCOUNT_USER)
    await enterPassword(page, password)
    await enterRecoveryCode(page, codes[3] ?? '')
    await page.waitForURL(CONSOLE)
    await expect(page.getByTestId('account-email')).toHaveText(ACCOUNT_USER)
    await signOut(page)
  })

  test('a login leads back to where the user was: the section of a refused change, or the page of a link', async ({ page }) => {
    await signIn(page, ACCOUNT_USER, password, (it) => enterRecoveryCode(it, codes[5] ?? ''))
    await page.goto(SECURITY)
    // A login grows old after 10 minutes, so the refusal of the server comes from here.
    await page.route('**/api/account/recovery-codes', (route) =>
      route.fulfill({ status: 403, contentType: 'application/json', body: JSON.stringify({ status: 403, error: 'reauthentication_required' }) }),
    )
    await page.getByRole('button', { name: 'Get new recovery codes' }).click()
    await page.getByRole('button', { name: 'Get new codes' }).click()
    await page.getByRole('alertdialog').getByRole('link', { name: 'Sign in again' }).click()
    await enterLogin(page, ACCOUNT_USER)
    await page.reload()
    await enterPassword(page, password)
    await enterRecoveryCode(page, codes[6] ?? '')
    await page.waitForURL(`${SECURITY}#recovery-codes`)
    await expect(page.getByRole('region', { name: 'Recovery codes' })).toBeInViewport({ ratio: 1 })
    await expect(page.getByRole('alertdialog')).toHaveCount(0)

    await signOut(page)
    await page.goto(`${CONSOLE}admin/audit?kind=USERS`)
    await enterLogin(page, ACCOUNT_USER)
    await enterPassword(page, password)
    await enterRecoveryCode(page, codes[7] ?? '')
    await page.waitForURL(`${CONSOLE}admin/audit?kind=USERS`)
    await signOut(page)
  })

  test('shows the logout on every page and forgets the account even when the server cannot be reached (V7.4.4, V14.3.1)', async ({
    page,
    context,
  }) => {
    await signIn(page, ACCOUNT_USER, password, (it) => enterRecoveryCode(it, codes[4] ?? ''))
    for (const path of ['', 'security', 'sessions']) {
      await page.goto(`${CONSOLE}${path}`)
      await expect(page.getByTestId('account-email')).toHaveText(ACCOUNT_USER)
      await expect(page.getByRole('button', { name: 'Account menu' })).toBeVisible()
    }
    await page.goto(SECURITY)
    await page.getByRole('button', { name: 'Account menu' }).click()
    await page.getByRole('menuitemradio', { name: '日本語' }).click()
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('サインイン方法')
    await expect(page.locator('html')).toHaveAttribute('lang', 'ja')
    expectLocalStorage(await page.evaluate(() => Object.entries(localStorage)), 'ja')
    await page.getByRole('button', { name: 'アカウントメニュー' }).click()
    await page.getByRole('menuitemradio', { name: 'English' }).click()
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Sign-in methods')

    await page.setViewportSize(NARROW)
    await expect(page.getByRole('button', { name: 'Open the navigation' })).toBeVisible()
    await expect(page.getByRole('navigation')).toHaveCount(0)
    await fitsWidth(page)
    await page.getByRole('button', { name: 'Open the navigation' }).click()
    const drawer = page.getByRole('dialog', { name: 'Navigation' })
    await drawer.getByRole('link', { name: 'Sessions' }).click()
    await expect(drawer).toHaveCount(0)
    await expect(page).toHaveURL(`${CONSOLE}sessions`)
    await expect(page.getByTestId('session').first()).toBeVisible()
    await fitsWidth(page)
    await page.setViewportSize({ width: 1280, height: 720 })

    await page.goto(SECURITY)
    await expect(page.getByTestId('totp-status')).toBeVisible()
    await page.getByRole('link', { name: 'Sessions' }).click()
    await expect(page.getByTestId('session').first()).toBeVisible()

    await page.route('**/api/account/logout', (route) => route.abort('internetdisconnected'))
    await chooseSignOut(page)
    await expect(page.getByTestId('signed-out-unconfirmed')).toContainText('did not confirm')
    await expect(page.getByText(ACCOUNT_USER)).toHaveCount(0)

    // Nothing answers now, so whatever the page shows of the account would come from what it kept.
    await page.route('**/api/**', (route) => route.abort('internetdisconnected'))
    await page.goBack()
    await expect(page).toHaveURL(SECURITY)
    await expect(page.getByRole('alert').first()).toContainText('could not be reached')
    await expect(page.getByTestId('account-email')).toHaveCount(0)
    await expect(page.getByTestId('totp-status')).toHaveCount(0)
    await expect(page.getByText(ACCOUNT_USER)).toHaveCount(0)
    expect(await sessionCookie(context)).toBeDefined()

    await page.unrouteAll()
    await page.goto(CONSOLE)
    await expect(page.getByTestId('account-email')).toHaveText(ACCOUNT_USER)
    await signOut(page)
    expect(await sessionCookie(context)).toBeUndefined()
    await sentToLogin(page)
  })
})
