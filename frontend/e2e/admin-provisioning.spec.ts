import type { APIRequestContext } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { api, contextApi, registerSp, uniqueSp } from './support/admin'
import { acceptInvitation, atConsole, CONSOLE, enrollTotp, PROVISIONING_ADMIN } from './support/login'
import { expect, test } from './support/test'

/** The service of the compose network, which only `worker` and this container reach. */
const SERVICE = 'http://scim:8080/scim/v2'
const TOKEN = 'local-scim-token'

interface Account {
  id: string
  active: boolean
  externalId: string
}

async function accountOf(request: APIRequestContext, email: string): Promise<Account | null> {
  const answer = await request.get(`${SERVICE}/Users?filter=${encodeURIComponent(`userName eq "${email}"`)}`, {
    headers: { Authorization: `Bearer ${TOKEN}` },
  })
  return ((await answer.json()) as { Resources: Account[] }).Resources[0] ?? null
}

test('the accounts in a service follow who is let in, who is not any more and who is erased', async ({ page, request, context }) => {
  test.setTimeout(150_000)
  await acceptInvitation(page, request, PROVISIONING_ADMIN)
  await enrollTotp(page)
  await atConsole(page, PROVISIONING_ADMIN)
  const { name, entityId } = uniqueSp()
  const email = `provisioned-${randomBytes(4).toString('hex')}@acme.test`
  const sp = await registerSp(page, name, entityId)
  const status = page.getByTestId('provisioning-status')
  let user = ''

  try {
    user = (JSON.parse((await api(page, 'POST', '/api/admin/users', { email, role: 'USER' })).body) as { id: string }).id
    expect((await api(page, 'POST', `/api/admin/service-providers/${sp}/users`, { userIds: [user] })).status).toBe(204)

    await page.goto(`${CONSOLE}admin/service-providers/${sp}`)
    await page.getByTestId('provisioning-link').click()
    await expect(page.getByText('Right now that is 1 person')).toBeVisible()
    await page.getByLabel('SCIM address').fill(SERVICE)
    await page.getByLabel('Token').fill('wrong')
    await page.getByRole('button', { name: 'Save and try it' }).click()
    await expect(status).toHaveAttribute('data-status', 'FAILED', { timeout: 20_000 })
    await expect(status).toContainText('does not accept the token')

    await page.getByRole('button', { name: 'Change the connection' }).click()
    const dialog = page.getByRole('dialog', { name: 'Change the connection' })
    await expect(dialog.getByLabel('SCIM address')).toHaveValue(SERVICE)
    await dialog.getByLabel('Token').fill(TOKEN)
    await dialog.getByRole('button', { name: 'Save and try it' }).click()
    await expect(status).toHaveAttribute('data-status', 'READY', { timeout: 20_000 })
    expect(await accountOf(request, email)).toBeNull()

    await page.getByRole('button', { name: 'Turn on', exact: true }).click()
    await page.getByRole('alertdialog').getByRole('button', { name: 'Turn on now' }).click()
    await expect(status).toHaveAttribute('data-status', 'DONE', { timeout: 30_000 })
    await expect(page.getByTestId('provisioning-accounts')).toHaveText('1 of 1')
    const created = await accountOf(request, email)
    expect(created?.active).toBe(true)
    expect(created?.externalId).not.toContain(user)

    expect((await api(page, 'POST', `/api/admin/service-providers/${sp}/users/removal`, { userIds: [user] })).status).toBe(204)
    await expect.poll(async () => (await accountOf(request, email))?.active, { timeout: 30_000 }).toBe(false)
    expect((await accountOf(request, email))?.id).toBe(created?.id)

    expect((await api(page, 'DELETE', `/api/admin/users/${user}`)).status).toBe(204)
    await expect.poll(() => accountOf(request, email), { timeout: 30_000 }).toBeNull()
    expect((await api(page, 'GET', `/api/admin/audit?targetType=USER&targetId=${user}`)).body).toContain('provisioning.account_deleted')
  } finally {
    // Asserting here would hide the failure of the test behind one of the cleanup.
    await contextApi(context, 'DELETE', `/api/admin/service-providers/${sp}`).catch(() => undefined)
    if (user !== '') await contextApi(context, 'DELETE', `/api/admin/users/${user}`).catch(() => undefined)
  }
})
