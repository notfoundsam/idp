import type { Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { api, contextApi, userIdOf } from './support/admin'
import { expectAccessible } from './support/axe'
import { host } from './support/domain'
import { ACME, acceptInvitation, atConsole, enrollTotp, fitsWidth, HANDBOOK_ADMIN, NARROW, newBrowser } from './support/login'
import { handbookIdOf } from './support/scim'
import { expect, test } from './support/test'

/** The pages of the product that `dev-tools/scim` plays, on what `worker` and the product API really send. */
const HANDBOOK_PAGE = `https://${host('handbook')}/?tenant=acme`

const rowOf = (page: Page, email: string) => page.locator('#accounts tbody tr').filter({ hasText: email })
const eventOf = (page: Page, title: string, email: string) => page.locator('#events li').filter({ hasText: title }).filter({ hasText: email })

test('Handbook shows how its accounts follow the console, and logs its users in and out', async ({ page, request, context, browser }) => {
  test.setTimeout(150_000)
  await acceptInvitation(page, request, HANDBOOK_ADMIN)
  await enrollTotp(page)
  await atConsole(page, HANDBOOK_ADMIN)
  const handbook = await handbookIdOf(page)
  const email = `demo-${randomBytes(4).toString('hex')}@acme.test`
  const reader = await newBrowser(browser)
  const shown = await context.newPage()
  let user: string | undefined

  try {
    await shown.goto(HANDBOOK_PAGE)

    await test.step('the product brings a user, who signs in to it', async () => {
      await shown.getByLabel('Email').fill(email)
      await shown.getByLabel('Name').fill('Dora Demo')
      await shown.getByRole('button', { name: 'Add through the product API' }).click()
      await expect(rowOf(shown, email)).toContainText('Product API')
      user = await userIdOf(page, email)
      expect(user).toBeDefined()

      await acceptInvitation(reader.page, request, email)
      await enrollTotp(reader.page)
      await atConsole(reader.page, email)
      await reader.page.goto(HANDBOOK_PAGE)
      await reader.page.getByRole('link', { name: 'Sign in with the IdP' }).click()
      await expect(reader.page.locator('#session')).toHaveText(`Signed in as ${email}`)
      await expect(rowOf(reader.page, email)).toHaveCount(1)
    })

    await test.step('trouble of the product shows in the console, and passes', async () => {
      await shown.getByLabel('Handbook answers the IdP').selectOption('token')
      await page.goto(`${ACME}/console/admin/service-providers/${handbook}/provisioning`)
      await page.getByRole('button', { name: 'Turn on', exact: true }).click()
      await page.getByRole('alertdialog').getByRole('button', { name: 'Turn on now' }).click()
      const status = page.getByTestId('provisioning-status')
      await expect(status).toHaveAttribute('data-status', 'BROKEN', { timeout: 30_000 })
      await expect(shown.locator('#events li').filter({ hasText: '401' }).first()).toBeVisible()
      await shown.getByLabel('Handbook answers the IdP').selectOption('none')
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
      await expect(rowOf(shown, email)).toContainText('Inactive')
      await expect(eventOf(shown, 'Session ended', email)).toBeVisible()
      await expect(reader.page.locator('#session')).toHaveText('Nobody is signed in here')
    })
  } finally {
    await shown.getByLabel('Handbook answers the IdP').selectOption('none').catch(() => undefined)
    await contextApi(context, 'DELETE', `/api/admin/service-providers/${handbook}/provisioning`).catch(() => undefined)
    if (user !== undefined) await contextApi(context, 'DELETE', `/api/admin/users/${user}`).catch(() => undefined)
    await reader.context.close()
  }
})
