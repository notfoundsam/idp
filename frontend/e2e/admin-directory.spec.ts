import type { APIRequestContext } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { api, contextApi, issuedLinks, registerSp, setFirstPassword, uniqueSp } from './support/admin'
import {
  ACME,
  acceptInvitation,
  atConsole,
  CONSOLE,
  DIRECTORY_ADMIN,
  enrollTotp,
  fitsWidth,
  FLOOR_ADMIN,
  NARROW,
  newBrowser,
  newPassword,
  sentToLogin,
} from './support/login'
import { authnRequest, responseTo, serveAcs, type TestSp } from './support/saml'
import { accountOf, expensesAccount, expensesIdOf, provisionedAt } from './support/scim'
import { expect, test } from './support/test'

const PATCH = 'urn:ietf:params:scim:api:messages:2.0:PatchOp'

/** The directory of the customer: it has a token and no browser, and writes its patches as Entra ID does. */
function directoryOf(request: APIRequestContext, token: string) {
  const call = (method: string, path: string, data?: object) =>
    request.fetch(`${ACME}/api/scim/v2${path}`, {
      method,
      data,
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/scim+json' },
    })
  const patch = (path: string, ...Operations: object[]) => call('PATCH', path, { schemas: [PATCH], Operations })
  return { call, patch }
}

/** The whole hub in one go: what the directory says ends in the accounts of a service and of a product. */
test('a directory brings in a user, whose group opens a service and a product with an account in each, and locks them out when they leave', async ({ page, request, browser, context }) => {
  test.setTimeout(180_000)
  await acceptInvitation(page, request, DIRECTORY_ADMIN)
  await enrollTotp(page)
  await atConsole(page, DIRECTORY_ADMIN)
  const suffix = randomBytes(4).toString('hex')
  const email = `employee-${suffix}@acme.test`
  const sp = uniqueSp()
  const service: TestSp = { entityId: sp.entityId, acs: `${sp.entityId}/acs` }
  let user = ''
  let provider = ''
  let expenses = ''

  try {
    provider = await registerSp(page, sp.name, sp.entityId)
    await provisionedAt(page, provider)
    expenses = await expensesIdOf(page)
    expect((await api(page, 'POST', `/api/admin/service-providers/${expenses}/provisioning/activation`)).status).toBe(204)
    await page.getByTestId('admin-nav').getByRole('link', { name: 'Directory sync' }).click()
    await expect(page.getByTestId('scim-address')).toHaveText(`${ACME}/api/scim/v2`)
    await page.getByRole('button', { name: 'Create a token' }).click()
    const creating = page.getByRole('dialog', { name: 'Create a token' })
    await creating.getByLabel('Name').fill(`Entra ID ${suffix}`)
    await creating.getByLabel('Lives for').selectOption('90')
    await creating.getByRole('button', { name: 'Create', exact: true }).click()
    const token = (await page.getByTestId('new-token').textContent()) ?? ''
    const directory = directoryOf(request, token)

    expect((await directory.call('GET', `/Users?filter=${encodeURIComponent(`userName eq "${email}"`)}`)).status()).toBe(200)
    const created = await directory.call('POST', '/Users', { userName: email, displayName: 'Emma Employee', externalId: suffix, active: true })
    expect(created.status()).toBe(201)
    user = ((await created.json()) as { id: string }).id
    const grouped = await directory.call('POST', '/Groups', { displayName: `Sales ${suffix}`, members: [{ value: user }] })
    expect(grouped.status()).toBe(201)
    const group = ((await grouped.json()) as { id: string }).id

    await page.goto(`${CONSOLE}admin/groups/${group}`)
    await expect(page.getByTestId('managed-badge')).toHaveText('Directory')
    await expect(page.getByTestId('pick-form')).toHaveCount(0)
    await page.getByLabel('Service', { exact: true }).selectOption(sp.name)
    await page.getByRole('button', { name: 'Let the group in' }).click()
    await expect(page.getByTestId('linked')).toHaveText(new RegExp(sp.name))

    expect((await api(page, 'POST', `/api/admin/service-providers/${expenses}/groups`, { groupIds: [group] })).status).toBe(204)
    // Before the first login, so the account waits for the person.
    const accounts = async () => [await accountOf(request, email), await expensesAccount(request, email)].map((it) => it?.active)
    await expect.poll(accounts, { timeout: 40_000 }).toEqual([true, true])
    const [inService, inProduct] = [await accountOf(request, email), await expensesAccount(request, email)]
    expect(inService?.externalId).not.toBe(inProduct?.externalId)

    const employee = await newBrowser(browser)
    await acceptInvitation(employee.page, request, email)
    await enrollTotp(employee.page)
    await atConsole(employee.page, email)
    await serveAcs(employee.page, service)
    expect(await responseTo(employee.page, ACME, service)).toContain('urn:oasis:names:tc:SAML:2.0:status:Success')

    const left = await directory.patch(`/Users/${user}`, { op: 'Replace', path: 'active', value: 'False' })
    expect(left.status()).toBe(200)
    await employee.page.goto(authnRequest(ACME, service).url)
    await expect(employee.page).toHaveURL(/\/login\/\?flow=/)
    await employee.context.close()
    await expect.poll(accounts, { timeout: 40_000 }).toEqual([false, false])

    await page.goto(`${CONSOLE}admin/users/${user}`)
    await expect(page.getByTestId('user-status')).toHaveText('Blocked')
    await expect(page.getByTestId('directory-blocks')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Unblock' })).toHaveCount(0)
    expect((await directory.call('DELETE', `/Groups/${group}`)).status()).toBe(204)

    await page.getByTestId('admin-nav').getByRole('link', { name: 'Directory sync' }).click()
    await expect(page.getByTestId('directory-token').filter({ hasText: suffix })).not.toContainText('Not yet')
    await page.getByRole('button', { name: 'Disconnect the directory' }).click()
    await page.getByRole('alertdialog').getByRole('button', { name: 'Disconnect', exact: true }).click()
    await expect(page.getByTestId('admin-notice')).toContainText('The directory is disconnected')
    expect((await directory.call('GET', '/Users')).status()).toBe(401)
    await page.goto(`${CONSOLE}admin/users/${user}`)
    await expect(page.getByRole('button', { name: 'Unblock' })).toBeVisible()
    expect((await api(page, 'GET', `/api/admin/audit?targetType=USER&targetId=${user}`)).body).toContain(`"actorName":"Entra ID ${suffix}"`)
  } finally {
    // Asserting here would hide the failure of the test behind one of the cleanup.
    await contextApi(context, 'POST', '/api/admin/directory/disconnection').catch(() => undefined)
    if (expenses !== '') await contextApi(context, 'DELETE', `/api/admin/service-providers/${expenses}/provisioning`).catch(() => undefined)
    if (user !== '') await contextApi(context, 'DELETE', `/api/admin/users/${user}`).catch(() => undefined)
    if (provider !== '') await contextApi(context, 'DELETE', `/api/admin/service-providers/${provider}`).catch(() => undefined)
  }
})

/** Somebody of the factory floor, whom the directory knows by a staff number and no mailbox. */
test('a directory brings in a user by a number, who gets in with the QR code the overview asks the admin for, and is locked out when they leave', async ({ page, request, browser, context }) => {
  test.setTimeout(120_000)
  await acceptInvitation(page, request, FLOOR_ADMIN)
  await enrollTotp(page)
  await atConsole(page, FLOOR_ADMIN)
  const number = `00${randomBytes(4).readUInt32BE()}`
  let user = ''

  try {
    const issued = await api(page, 'POST', '/api/admin/directory/tokens', { name: `Floor ${number}`, days: 1 })
    expect(issued.status).toBe(201)
    const directory = directoryOf(request, (JSON.parse(issued.body) as { token: string }).token)
    const created = await directory.call('POST', '/Users', { userName: number, displayName: 'Flora Floor', externalId: number, active: true })
    expect(created.status()).toBe(201)
    const resource = (await created.json()) as { id: string; userName: string; emails?: unknown }
    user = resource.id
    expect([resource.userName, resource.emails]).toEqual([number, undefined])

    for (const locale of ['en-US', 'ru-RU', 'ja-JP']) {
      const phone = await browser.newContext({ locale, viewport: NARROW, isMobile: true, hasTouch: true, storageState: await context.storageState() })
      const small = await phone.newPage()
      await small.goto(CONSOLE)
      await expect(small.getByTestId('attention').filter({ hasText: 'QR' })).toBeVisible()
      await fitsWidth(small)
      await small.goto(`${CONSOLE}admin/directory`)
      await expect(small.getByTestId('managed-counts')).toBeVisible()
      await fitsWidth(small)
      await phone.close()
    }

    await page.goto(CONSOLE)
    await page.getByTestId('attention').getByRole('link', { name: /QR code to sign in$/ }).click()
    await expect(page.getByTestId('link-user').filter({ hasText: number })).toBeVisible()
    const links = await issuedLinks(page, () => page.getByRole('button', { name: /^Make \d+ QR codes?$/ }).click())

    const employee = await newBrowser(browser)
    await setFirstPassword(
      employee.page,
      links.find((it) => it.username === number),
      newPassword(),
    )
    await enrollTotp(employee.page)
    await atConsole(employee.page, number)

    expect((await directory.patch(`/Users/${user}`, { op: 'Replace', path: 'active', value: 'False' })).status()).toBe(200)
    await sentToLogin(employee.page)
    await employee.context.close()
  } finally {
    // Asserting here would hide the failure of the test behind one of the cleanup.
    await contextApi(context, 'POST', '/api/admin/directory/disconnection').catch(() => undefined)
    if (user !== '') await contextApi(context, 'DELETE', `/api/admin/users/${user}`).catch(() => undefined)
  }
})
