import type { Page } from '@playwright/test'
import { api } from './support/admin'
import { acceptInvitation, atConsole, enrollTotp, FREE_ADMIN, FREE_SECOND_ADMIN, GLOBEX, newBrowser, newPassword } from './support/login'
import { linkFromMail, mailIds } from './support/mail'
import { expect, test } from './support/test'

const CONSOLE = `${GLOBEX}/console/`

interface Entitlements {
  plan: string
  limits: { MAX_USERS: number | null }
  usage: { MAX_USERS: number }
}

async function entitlements(page: Page): Promise<Entitlements> {
  const answer = await api(page, 'GET', '/api/admin/entitlements')
  expect(answer.status).toBe(200)
  return JSON.parse(answer.body) as Entitlements
}

async function card(page: Page, email: string) {
  await page.goto(`${CONSOLE}admin/users`)
  await page.getByLabel('Email address').fill(email)
  await page.getByRole('button', { name: 'Find' }).click()
  await page.getByTestId('found-user').getByRole('link').click()
  await expect(page.getByTestId('user-email')).toHaveText(email)
}

/**
 * `globex` stays on FREE with a user limit of 1, which `dev-tools/e2e-invitation.sh` sets below the two admins it invites, as a
 * downgrade would leave a tenant. A plan change reaches `app` within its cache of 30 seconds, so the test waits for the limit. FREE
 * invites nobody, so the test erases the second admin that script invited, and a run again needs the script first.
 */
test('a FREE tenant sees its plan and read-only sections, and still re-sends an invitation, takes the admin role away, blocks and erases', async ({ page, request, browser }) => {
  test.setTimeout(150_000)
  await acceptInvitation(page, request, FREE_ADMIN)
  await enrollTotp(page)
  await atConsole(page, FREE_ADMIN, GLOBEX)
  await expect.poll(async () => (await entitlements(page)).limits.MAX_USERS, { timeout: 45_000, intervals: [1_000] }).toBe(1)
  const read = await entitlements(page)
  expect(read.plan).toBe('FREE')

  await page.getByRole('link', { name: 'Users' }).click()
  await expect(page.getByTestId('user-count')).toContainText(`${read.usage.MAX_USERS} of 1 users`)
  await expect(page.getByTestId('user-limit')).toContainText('nobody can be invited or unblocked')
  await expect(page.getByTestId('invite-form')).toHaveCount(0)
  await expect(page.getByTestId('hub-banner')).toContainText('Available in Hub')
  await expect(page.getByTestId('hub-banner')).toContainText('Inviting users')

  await expect(page.getByTestId('plan-badge')).toHaveText('Free')
  await page.getByRole('link', { name: 'Plan', exact: true }).click()
  await expect(page).toHaveURL(`${CONSOLE}admin/plan`)
  await expect(page.getByTestId('plan-name')).toHaveText('Free')
  await expect(page.getByTestId('plan-feature')).toHaveText([/Managing users.*In Hub/, /Your own policy.*In Hub/, /Your own services.*In Hub/])
  await expect(page.getByTestId('plan-users')).toContainText(`${read.usage.MAX_USERS} of 1`)
  await expect(page.getByTestId('plan-users')).toHaveAttribute('data-state', 'danger')
  await expect(page.getByTestId('sales-contact')).toHaveAttribute('href', 'mailto:sales@idp.test')
  await page.reload()
  await expect(page.getByTestId('plan-name')).toHaveText('Free')

  await page.getByRole('link', { name: 'Policy' }).click()
  await expect(page.getByTestId('hub-banner')).toContainText('Choosing the sign-in and session policy')
  await expect(page.getByLabel('Idle timeout, minutes')).toBeDisabled()
  await expect(page.getByLabel('Users sign in with a second factor')).toBeDisabled()
  await expect(page.getByRole('button', { name: 'Save policy' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Reset to the defaults' })).toBeEnabled()

  await page.getByRole('link', { name: 'Services' }).click()
  await expect(page.getByRole('heading', { name: 'Connected services' })).toBeVisible()
  await expect(page.getByTestId('import-form')).toHaveCount(0)
  await expect(page.getByTestId('hub-banner')).toContainText('Connecting your own services')

  await card(page, FREE_SECOND_ADMIN)
  await expect(page.getByTestId('user-status')).toContainText('Invited')
  await expect(page.getByTestId('role-form')).toBeVisible()
  const earlier = await mailIds(request, FREE_SECOND_ADMIN, 'You are invited')
  await page.getByRole('button', { name: 'Send the invitation again' }).click()
  await expect(page.getByTestId('admin-notice')).toContainText('A new invitation is on its way')

  const member = await newBrowser(browser)
  await member.page.goto(await linkFromMail(request, { to: FREE_SECOND_ADMIN, subject: 'You are invited', path: '/invite', skip: earlier }))
  await member.page.getByLabel('New password').fill(newPassword())
  await member.page.getByRole('button', { name: 'Set password' }).click()
  await enrollTotp(member.page)
  await atConsole(member.page, FREE_SECOND_ADMIN, GLOBEX)
  await member.context.close()

  await page.reload()
  await expect(page.getByTestId('user-status')).toHaveText('Active')
  await page.getByLabel('Role', { exact: true }).selectOption('USER')
  await page.getByRole('button', { name: 'Change role' }).click()
  await expect(page.getByTestId('user-role')).toHaveText('User')
  await expect(page.getByTestId('role-form')).toHaveCount(0)
  await page.getByRole('button', { name: 'Block' }).click()
  await expect(page.getByTestId('user-status')).toHaveText('Blocked')
  await page.getByRole('button', { name: 'Unblock' }).click()
  const limit = page.getByRole('dialog', { name: 'The user limit is reached' })
  await expect(limit).toContainText('as many invited and active users as the Free plan allows')
  await limit.getByRole('button', { name: 'Close' }).click()
  await expect(limit).toHaveCount(0)
  await expect(page.getByRole('alert')).toContainText('as many invited and active users as its plan allows')
  await expect(page.getByTestId('user-status')).toHaveText('Blocked')

  await page.getByRole('button', { name: 'Erase user' }).click()
  await page.getByRole('button', { name: 'Erase for good' }).click()
  await expect(page).toHaveURL(`${CONSOLE}admin/users`)
  await expect(page.getByTestId('admin-notice')).toHaveText(`${FREE_SECOND_ADMIN} is erased.`)
  await expect(page.getByTestId('user-count')).toContainText(`${read.usage.MAX_USERS - 1} of 1 users`)
})
