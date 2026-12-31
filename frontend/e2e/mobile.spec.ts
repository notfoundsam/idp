import type { Locator, Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { api, contextApi, registerSp, uniqueSp } from './support/admin'
import { expectAccessible } from './support/axe'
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
  NARROW,
  newBrowser,
} from './support/login'
import { expect, test } from './support/test'

const CARD = /\/console\/admin\/users\/([0-9a-f-]{36})$/

/** Below 1024px the navigation is a drawer behind ☰, which closes once a link of it is tapped. On a phone it covers the whole screen. */
async function navigate(page: Page, link: string) {
  await page.getByRole('button', { name: 'Open the navigation' }).tap()
  const drawer = page.getByRole('dialog', { name: 'Navigation' })
  await expect(drawer.getByRole('link', { name: link, exact: true })).toBeVisible()
  expect(await drawer.boundingBox()).toEqual({ x: 0, y: 0, ...page.viewportSize() })
  await fitsWidth(page)
  await expectAccessible(page)
  await drawer.getByRole('link', { name: link, exact: true }).tap()
  await expect(drawer).toHaveCount(0)
}

/** Opens [path] of the console of [origin], waits for [shown], which tells that the page has read what it shows, and checks it. */
async function opened(page: Page, origin: string, path: string, shown: Locator) {
  await page.goto(`${origin}/console/${path}`)
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  await expect(shown.first()).toBeVisible()
  await fitsWidth(page)
  await expectAccessible(page)
}

/**
 * Every page of [admin], with a dialog of each kind open, on the narrowest phone the pages support, also for axe. The invitation is a
 * form on a plan that has it and the explanation of Hub on one that lacks it. A tenant that may connect services has one, which the
 * test connected.
 */
async function everyPageFits(page: Page, origin: string, admin: string, service?: string, group?: string) {
  await page.setViewportSize(NARROW)
  await opened(page, origin, '', page.getByTestId('overview-number'))
  await opened(page, origin, 'security', page.getByTestId('totp-status'))
  await opened(page, origin, 'sessions', page.getByTestId('session'))

  await opened(page, origin, 'admin/users', page.getByTestId('user-count'))
  await page.getByRole('button', { name: /^Invite a user/ }).tap()
  const inviting = page.getByRole('dialog')
  await expect(inviting).toBeVisible()
  await fitsWidth(page, inviting)
  await expectAccessible(page)
  await inviting.getByRole('button', { name: 'Close' }).tap()
  await expect(inviting).toHaveCount(0)
  await page.getByRole('button', { name: 'Sign everyone out' }).tap()
  const endingAll = page.getByRole('alertdialog', { name: 'Sign everyone out?' })
  await expect(endingAll).toBeVisible()
  await fitsWidth(page, endingAll)
  await expectAccessible(page)
  await endingAll.getByRole('button', { name: 'Cancel' }).tap()
  await expect(endingAll).toHaveCount(0)
  await page.getByLabel('Email or username').fill(admin)
  await page.getByRole('button', { name: 'Find' }).tap()
  await page.getByTestId('found-user').getByRole('link').tap()
  await expect(page.getByTestId('user-login')).toHaveText(admin)
  await fitsWidth(page)
  await expectAccessible(page)

  if (service === undefined) {
    await opened(page, origin, 'admin/service-providers', page.getByTestId(/^(service-provider-item|no-service-providers)$/))
  } else {
    const row = page.getByTestId('service-provider-item').filter({ hasText: service })
    await opened(page, origin, 'admin/service-providers', row)
    await row.getByRole('button', { name: `Actions for ${service}` }).tap()
    await expect(page.getByRole('menu')).toBeVisible()
    await expectAccessible(page)
    await page.keyboard.press('Escape')
    await expect(page.getByRole('menu')).toHaveCount(0)
    await row.getByRole('link').first().tap()
    await expect(page.getByTestId('sp-entity-id')).toBeVisible()
    await fitsWidth(page)
    await expectAccessible(page)
    await page.getByTestId('provisioning-link').tap()
    await expect(page.getByRole('heading', { level: 1, name: 'Accounts in the service' })).toBeVisible()
    await fitsWidth(page)
    await expectAccessible(page)
  }
  await opened(page, origin, 'admin/groups', page.getByTestId(/^(group-item|no-groups)$/))
  if (group !== undefined) await opened(page, origin, `admin/groups/${group}`, page.getByTestId('assigned-user'))
  await opened(page, origin, 'admin/users/import', page.getByRole('heading', { level: 1, name: 'Many users at once' }))
  await opened(page, origin, 'admin/users/links', page.getByTestId(/^(link-user|no-link-users)$/))
  await opened(page, origin, 'admin/users/links?again', page.getByTestId(/^(link-user|no-link-users)$/))
  await opened(page, origin, 'admin/directory', page.getByTestId(/^(directory-token|no-directory-tokens)$/))
  await opened(page, origin, 'admin/signing-keys', page.getByTestId('signing-key'))
  await opened(page, origin, 'admin/policy', page.getByRole('heading', { level: 2 }))
  await opened(page, origin, 'admin/audit', page.getByTestId(/^(audit-entry|no-audit-entries)$/))
  await opened(page, origin, 'admin/plan', page.getByTestId('plan-feature'))
}

test('on a phone an admin signs in with the password and TOTP, finds a user through the drawer, blocks them and sees every page at 360px', async ({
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
  const sp = uniqueSp()
  let user = ''
  let service = ''
  let group = ''
  try {
    service = await registerSp(page, sp.name, sp.entityId)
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
    await page.getByLabel('Email or username').fill(target)
    await page.getByRole('button', { name: 'Find' }).tap()
    await expect(page.getByTestId('found-user')).toContainText('Active')
    await fitsWidth(page)
    await page.getByTestId('found-user').getByRole('link').tap()
    await expect(page).toHaveURL(CARD)
    await expect(page.getByTestId('user-login')).toHaveText(target)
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

    const created = await api(page, 'POST', '/api/admin/groups', { name: `A group with quite a long name ${sp.name}` })
    expect(created.status).toBe(201)
    group = (JSON.parse(created.body) as { id: string }).id
    expect((await api(page, 'POST', `/api/admin/groups/${group}/members`, { userIds: [user] })).status).toBe(204)

    await everyPageFits(page, ACME, MOBILE_ADMIN, sp.name, group)
  } finally {
    // Asserting here would hide the failure of the test behind one of the cleanup.
    if (user !== '') await contextApi(context, 'DELETE', `/api/admin/users/${user}`).catch(() => undefined)
    if (group !== '') await contextApi(context, 'DELETE', `/api/admin/groups/${group}`).catch(() => undefined)
    if (service !== '') await contextApi(context, 'DELETE', `/api/admin/service-providers/${service}`).catch(() => undefined)
  }
})

test('on a phone the admin of a FREE tenant opens the Plan page from the drawer and sees every page at 360px', async ({ page, request }) => {
  test.setTimeout(150_000)
  await acceptInvitation(page, request, MOBILE_FREE_ADMIN)
  await enrollTotp(page)
  await atConsole(page, MOBILE_FREE_ADMIN, GLOBEX)
  await fitsWidth(page)

  await navigate(page, 'Plan')
  await expect(page).toHaveURL(`${GLOBEX}/console/admin/plan`)
  await expect(page.getByTestId('plan-name')).toHaveText('Free')
  await expect(page.getByTestId('plan-feature')).toHaveText([
    /Managing users.*In Hub/,
    /Your own sign-in policy.*In Hub/,
    /Your own services.*In Hub/,
    /Groups.*In Hub/,
    /Accounts in services.*In Hub/,
    /Directory sync.*In Hub/,
    /Own address.*Included/,
  ])
  await expect(page.getByTestId('plan-users')).toHaveAttribute('data-state', 'danger')
  await expect(page.getByTestId('sales-contact')).toHaveAttribute('href', 'mailto:sales@idp.test')
  await fitsWidth(page)

  await everyPageFits(page, GLOBEX, MOBILE_FREE_ADMIN)
})
