import type { Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { api, contextApi, setFirstPassword, userIdOf, type AccessLink } from './support/admin'
import { expectAccessible } from './support/axe'
import { host } from './support/domain'
import { ACME, acceptInvitation, atConsole, enrollTotp, fitsWidth, EXPENSES_ADMIN, NARROW, newBrowser, newPassword, NO_ACCESS } from './support/login'
import { mailIds } from './support/mail'
import { expensesIdOf } from './support/scim'
import { expect, test } from './support/test'

/** The pages of the product that `dev-tools/scim` plays, on what `worker` and the product API really send. */
const EXPENSES_PAGE = `https://${host('expenses')}/?tenant=acme`
const CLOCK_PAGE = `https://${host('time-clock')}/?tenant=acme`

const rowOf = (page: Page, login: string) => page.locator('#accounts tbody tr').filter({ hasText: login })
const eventOf = (page: Page, title: string, email: string) => page.locator('#events li').filter({ hasText: title }).filter({ hasText: email })

async function add(page: Page, login: string, name: string) {
  await page.getByLabel('Email or username', { exact: true }).fill(login)
  await page.getByLabel('Name', { exact: true }).fill(name)
  await page.getByRole('button', { name: 'Add', exact: true }).click()
  await page.getByLabel('Search').fill(login)
  await expect(rowOf(page, login)).toContainText('Product API')
}

test('two products share their users through the IdP, follow the console and log people in and out', async ({ page, request, context, browser }) => {
  test.setTimeout(200_000)
  await acceptInvitation(page, request, EXPENSES_ADMIN)
  await enrollTotp(page)
  await atConsole(page, EXPENSES_ADMIN)
  const expenses = await expensesIdOf(page)
  const email = `demo-${randomBytes(4).toString('hex')}@acme.test`
  const reader = await newBrowser(browser)
  const shown = await context.newPage()
  let user: string | undefined
  const number = `00${randomBytes(4).readUInt32BE()}`
  let worker: string | undefined

  try {
    await shown.goto(`${EXPENSES_PAGE}#users`)

    await test.step('the product brings a user, who signs in to it', async () => {
      await add(shown, email, 'Dora Demo')
      user = await userIdOf(page, email)
      expect(user).toBeDefined()

      await acceptInvitation(reader.page, request, email)
      await enrollTotp(reader.page)
      await atConsole(reader.page, email)
      await reader.page.goto(EXPENSES_PAGE)
      await reader.page.getByRole('link', { name: 'Sign in with the IdP' }).click()
      await expect(reader.page.locator('#session')).toHaveText(`Signed in as ${email}`)
      await reader.page.getByLabel('What for').fill('Taxi')
      await reader.page.getByLabel('Amount').fill('12.50')
      await reader.page.getByRole('button', { name: 'Hand in' }).click()
      await expect(reader.page.locator('#expenses-total')).toHaveText('€12.50 handed in')
    })

    await test.step('a product that does not know the person says so, with a reference the admin finds in the journal', async () => {
      await reader.page.goto(CLOCK_PAGE)
      await reader.page.getByRole('link', { name: 'Sign in with the IdP' }).click()
      await expect(reader.page).toHaveURL(NO_ACCESS)
      await expect(reader.page.getByTestId('no-access')).toContainText('You do not have access to Time Clock')
      await expect(reader.page.getByTestId('refusal')).toContainText(email)
      const reference = new URL(reader.page.url()).searchParams.get('reference') ?? ''
      await page.goto(`${ACME}/console/admin/audit`)
      await page.getByLabel('Reference').fill(reference.toLowerCase().replace('-', ' '))
      await page.getByRole('button', { name: 'Show', exact: true }).click()
      await expect(page.getByTestId('audit-entry')).toHaveCount(1)
      await expect(page.getByTestId('audit-entry')).toContainText('Sign-in to a service refused')
      await expect(page.getByTestId('audit-reference')).toHaveText(reference)
      await expectAccessible(reader.page)
      await reader.page.setViewportSize(NARROW)
      await fitsWidth(reader.page)

      await reader.page.getByRole('link', { name: 'Back to Time Clock' }).click()
      await expect(reader.page.locator('#tenant')).toHaveValue('acme')
      await expect(reader.page.locator('#session')).toHaveText('Nobody is signed in here')
    })

    await test.step('a second product adds the same person, whom the IdP knows, and one login opens both', async () => {
      const clock = await context.newPage()
      await clock.goto(`${CLOCK_PAGE}#users`)
      const mails = await mailIds(request, email, 'You are invited')
      await add(clock, email, 'Dora Demo')
      await expect(rowOf(clock, email)).toContainText('Yes')
      await clock.getByRole('link', { name: 'Behind the scenes' }).click()
      await expect(eventOf(clock, 'Bring a user', email)).toContainText('knew this person already')
      expect(await mailIds(request, email, 'You are invited')).toEqual(mails)

      await reader.page.goto(CLOCK_PAGE)
      await reader.page.getByRole('link', { name: 'Sign in with the IdP' }).click()
      await reader.page.getByRole('button', { name: 'Clock in' }).click()
      await expect(reader.page.locator('#clock-now')).toContainText('At work since')

      let release = () => {}
      const held = new Promise<void>((resolve) => (release = resolve))
      await reader.page.route('**/state?*', async (route) => {
        await held
        await route.continue()
      })
      await reader.page.reload()
      await expect(reader.page.getByRole('heading', { level: 1 })).toHaveText('Time Clock')
      await expect(reader.page.getByRole('banner')).toHaveCSS('background-color', 'rgb(29, 78, 137)')
      await expect(reader.page.getByRole('link', { name: 'Sign in with the IdP' })).toBeHidden()
      release()
      await expect(reader.page.locator('#session')).toHaveText(`Signed in as ${email}`)
      await reader.page.unrouteAll({ behavior: 'wait' })
      await reader.page.goto(EXPENSES_PAGE)
      await expectAccessible(clock)
      await clock.close()
    })

    await test.step('trouble of the product shows in the console, and passes', async () => {
      await shown.getByRole('link', { name: 'Behind the scenes' }).click()
      await shown.getByLabel('How the product answers the IdP').selectOption('token')
      await page.goto(`${ACME}/console/admin/service-providers/${expenses}/provisioning`)
      await page.getByRole('button', { name: 'Turn on', exact: true }).click()
      await page.getByRole('alertdialog').getByRole('button', { name: 'Turn on now' }).click()
      const status = page.getByTestId('provisioning-status')
      await expect(status).toHaveAttribute('data-status', 'BROKEN', { timeout: 30_000 })
      await expect(shown.locator('#events li').filter({ hasText: '401' }).first()).toBeVisible()
      await shown.getByLabel('How the product answers the IdP').selectOption('none')
      await page.getByRole('button', { name: 'Send everything again' }).click()
      await expect(status).toHaveAttribute('data-status', 'DONE', { timeout: 30_000 })
    })

    await expectAccessible(shown)
    await shown.setViewportSize(NARROW)
    await fitsWidth(shown)

    await test.step('an admin blocks the user, who is out of the product at once', async () => {
      await expect(eventOf(shown, 'Create an account', email).filter({ hasText: '409' })).toHaveCount(1, { timeout: 60_000 })
      expect((await api(page, 'POST', `/api/admin/users/${user}/block`)).status).toBeLessThan(300)
      await expect(eventOf(shown, 'Take the access away', email)).toBeVisible({ timeout: 30_000 })
      await expect(eventOf(shown, 'Session ended', email)).toBeVisible()
      await shown.getByRole('link', { name: 'Users' }).click()
      await expect(rowOf(shown, email)).toContainText('Inactive')
      await expect(reader.page.locator('#session')).toHaveText('Nobody is signed in here')
    })

    await test.step('the product brings somebody without an email by a number, who gets in by the QR code of the admin and goes the same way', async () => {
      await add(shown, number, 'Flora Floor')
      await shown.getByRole('link', { name: 'Behind the scenes' }).click()
      await expect(eventOf(shown, 'Bring a user', number)).toContainText('hands them a QR code')
      worker = await userIdOf(page, number)
      const issued = await api(page, 'POST', '/api/admin/users/activation-links', { userIds: [worker] })
      expect(issued.status).toBe(200)

      const phone = await newBrowser(browser)
      await setFirstPassword(phone.page, (JSON.parse(issued.body) as { links: AccessLink[] }).links[0], newPassword())
      await enrollTotp(phone.page)
      await atConsole(phone.page, number)
      await phone.page.goto(EXPENSES_PAGE)
      await phone.page.getByRole('link', { name: 'Sign in with the IdP' }).click()
      await expect(phone.page.locator('#session')).toHaveText(`Signed in as ${number}`)

      await expect(eventOf(shown, 'Create an account', number).filter({ hasText: '409' })).toHaveCount(1, { timeout: 60_000 })
      expect((await api(page, 'POST', `/api/admin/users/${worker}/block`)).status).toBeLessThan(300)
      await expect(eventOf(shown, 'Take the access away', number)).toBeVisible({ timeout: 30_000 })
      await shown.getByRole('link', { name: 'Users' }).click()
      await expect(rowOf(shown, number)).toContainText('Inactive')
      await expect(phone.page.locator('#session')).toHaveText('Nobody is signed in here')
      await phone.context.close()
    })
  } finally {
    await shown.goto(`${EXPENSES_PAGE}#inside`)
    await shown.getByLabel('How the product answers the IdP').selectOption('none', { timeout: 5_000 }).catch(() => undefined)
    await contextApi(context, 'DELETE', `/api/admin/service-providers/${expenses}/provisioning`).catch(() => undefined)
    for (const id of [user, worker]) if (id !== undefined) await contextApi(context, 'DELETE', `/api/admin/users/${id}`).catch(() => undefined)
    await reader.context.close()
  }
})
