import type { Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { api, contextApi } from './support/admin'
import {
  acceptInvitation,
  ACME,
  atConsole,
  CONSOLE,
  enrollTotp,
  enterLogin,
  enterPassword,
  enterTotp,
  fitsWidth,
  GLOBEX,
  MOBILE_ADMIN,
  MOBILE_FREE_ADMIN,
  newBrowser,
} from './support/login'
import { expect, test } from './support/test'

const CARD = /\/console\/admin\/users\/([0-9a-f-]{36})$/

/** Below 1024px the navigation is a drawer behind ☰, which closes once a link of it is tapped. */
async function navigate(page: Page, link: string) {
  await page.getByRole('button', { name: 'Open the navigation' }).tap()
  const drawer = page.getByRole('dialog', { name: 'Navigation' })
  await expect(drawer.getByRole('link', { name: link, exact: true })).toBeVisible()
  await fitsWidth(page)
  await drawer.getByRole('link', { name: link, exact: true }).tap()
  await expect(drawer).toHaveCount(0)
}

test('on a phone an admin signs in with the password and TOTP, finds a user through the drawer and blocks them', async ({
  page,
  request,
  browser,
  context,
}) => {
  test.setTimeout(150_000)
  const password = await acceptInvitation(page, request, MOBILE_ADMIN)
  const { secret } = await enrollTotp(page)
  await atConsole(page, MOBILE_ADMIN)
  await expect(page.getByRole('navigation')).toHaveCount(0)
  await page.getByRole('button', { name: 'Account menu' }).tap()
  await page.getByRole('menuitem', { name: 'Sign out' }).tap()
  await expect(page.getByTestId('signed-out')).toBeVisible()
  await fitsWidth(page)

  await page.goto(`${ACME}/login/`)
  await fitsWidth(page)
  await enterLogin(page, MOBILE_ADMIN)
  await expect(page.getByTestId('flow-login')).toHaveText(MOBILE_ADMIN)
  await fitsWidth(page)
  await enterPassword(page, password)
  await expect(page.getByLabel('Code from your authenticator app')).toBeVisible()
  await fitsWidth(page)
  await enterTotp(page, secret)
  await atConsole(page, MOBILE_ADMIN)
  await fitsWidth(page)

  const target = `e2e-${randomBytes(6).toString('hex')}@acme.test`
  let user = ''
  try {
    const invited = await api(page, 'POST', '/api/admin/users', { email: target, role: 'USER' })
    expect(invited.status).toBe(201)
    user = (JSON.parse(invited.body) as { id: string }).id
    const member = await newBrowser(browser)
    await acceptInvitation(member.page, request, target)
    await enrollTotp(member.page)
    await atConsole(member.page, target)
    await member.context.close()

    await navigate(page, 'Users')
    await expect(page).toHaveURL(`${CONSOLE}admin/users`)
    await page.getByLabel('Email address').fill(target)
    await page.getByRole('button', { name: 'Find' }).tap()
    await expect(page.getByTestId('found-user')).toContainText('Active')
    await fitsWidth(page)
    await page.getByTestId('found-user').getByRole('link').tap()
    await expect(page).toHaveURL(CARD)
    await expect(page.getByTestId('user-email')).toHaveText(target)
    await fitsWidth(page)

    const danger = page.getByRole('region', { name: 'Danger zone' })
    await danger.getByRole('button', { name: 'Block', exact: true }).tap()
    const blocking = page.getByRole('alertdialog', { name: `Block ${target}?` })
    await expect(blocking).toBeVisible()
    await fitsWidth(page)
    await blocking.getByRole('button', { name: 'Block user' }).tap()
    await expect(blocking).toHaveCount(0)
    await expect(page.getByTestId('user-status')).toHaveText('Blocked')
    await expect(danger.getByRole('button', { name: 'Unblock' })).toBeVisible()
  } finally {
    if (user !== '') expect([204, 404]).toContain((await contextApi(context, 'DELETE', `/api/admin/users/${user}`)).status)
  }
})

test('on a phone the admin of a FREE tenant opens the Plan page from the drawer', async ({ page, request }) => {
  await acceptInvitation(page, request, MOBILE_FREE_ADMIN)
  await enrollTotp(page)
  await atConsole(page, MOBILE_FREE_ADMIN, GLOBEX)
  await fitsWidth(page)

  await navigate(page, 'Plan')
  await expect(page).toHaveURL(`${GLOBEX}/console/admin/plan`)
  await expect(page.getByTestId('plan-name')).toHaveText('Free')
  await expect(page.getByTestId('plan-feature')).toHaveText([/Managing users.*In Hub/, /Your own policy.*In Hub/, /Your own services.*In Hub/])
  await expect(page.getByTestId('plan-users')).toHaveAttribute('data-state', 'danger')
  await expect(page.getByTestId('sales-contact')).toHaveAttribute('href', 'mailto:sales@idp.test')
  await fitsWidth(page)
})
