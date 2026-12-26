import type { BrowserContext, Page, Response } from '@playwright/test'
import { ACME, atConsole, CAROL, enterLogin, enterPassword, enterTotp, newBrowser } from './support/login'
import { expect, test } from './support/test'

const DEVICE_COOKIE = '__Host-device'
const NINETY_DAYS = 90 * 24 * 60 * 60
/** The clock of the Docker VM may lag the host's. */
const CLOCK_SKEW = 5 * 60

async function deviceCookie(context: BrowserContext) {
  return (await context.cookies(ACME)).find((it) => it.name === DEVICE_COOKIE)
}

/** The `Set-Cookie` of the device in [response], as the server wrote it. */
async function issuedDevice(response: Response): Promise<string | undefined> {
  const headers = await response.headersArray()
  return headers.find((it) => it.name.toLowerCase() === 'set-cookie' && it.value.startsWith(`${DEVICE_COOKIE}=`))?.value
}

/** Signs in with the password and TOTP, and answers the response that completed the flow. */
async function signInWithMfa(page: Page): Promise<Response> {
  await page.goto(`${ACME}/login/`)
  await enterLogin(page, CAROL.login)
  await enterPassword(page, CAROL.password)
  const [completed] = await Promise.all([
    page.waitForResponse((it) => /\/api\/flows\/[0-9a-f-]{36}\/complete$/.test(it.url()) && it.request().method() === 'POST'),
    enterTotp(page, CAROL),
  ])
  await atConsole(page, CAROL.login)
  return completed
}

async function signOut(page: Page) {
  await page.getByRole('button', { name: 'Account menu' }).click()
  await page.getByRole('menuitem', { name: 'Sign out' }).click()
  await expect(page.getByTestId('signed-out')).toBeVisible()
}

test.describe('the trusted device', () => {
  test('a login with MFA marks the browser for 90 days, and the next login keeps the same mark', async ({ browser }) => {
    const { context, page } = await newBrowser(browser)
    await page.goto(`${ACME}/login/`)
    expect(await deviceCookie(context)).toBeUndefined()

    const first = await signInWithMfa(page)
    const header = await issuedDevice(first)
    expect(header).toBeDefined()
    const attributes = (header ?? '').split('; ').slice(1)
    expect(attributes.sort()).toEqual(['HttpOnly', `Max-Age=${NINETY_DAYS}`, 'Path=/', 'SameSite=Strict', 'Secure'])

    const device = await deviceCookie(context)
    expect(device).toMatchObject({ httpOnly: true, secure: true, sameSite: 'Strict', path: '/', domain: new URL(ACME).hostname })
    expect(device?.value).toMatch(/^[A-Za-z0-9_-]{43}$/)
    const now = Date.now() / 1000
    expect(device?.expires).toBeGreaterThan(now + NINETY_DAYS - CLOCK_SKEW)
    expect(device?.expires).toBeLessThan(now + NINETY_DAYS + CLOCK_SKEW)
    expect(await page.evaluate(() => document.cookie)).not.toContain(DEVICE_COOKIE)

    await signOut(page)
    expect((await deviceCookie(context))?.value).toBe(device?.value)

    const second = await signInWithMfa(page)
    expect(await issuedDevice(second)).toBe(header)
    expect((await deviceCookie(context))?.value).toBe(device?.value)
    await context.close()
  })

  test('a fresh browser has no mark, not even after it opened the login', async ({ browser }) => {
    const { context, page } = await newBrowser(browser)
    expect(await deviceCookie(context)).toBeUndefined()
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, CAROL.login)
    await expect(page.getByLabel('Password')).toBeVisible()
    expect(await deviceCookie(context)).toBeUndefined()
    await context.close()
  })
})
