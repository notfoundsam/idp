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
  await page.getByLabel('Email or username').fill(email)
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

  await page.getByTestId('admin-nav').getByRole('link', { name: 'Users' }).click()
  await expect(page.getByTestId('user-count')).toContainText(`${read.usage.MAX_USERS} of 1`)
  await expect(page.getByTestId('user-count')).toHaveAttribute('data-state', 'danger')
  await expect(page.getByTestId('user-limit')).toContainText('nobody can be invited or unblocked')
  await expect(page.getByTestId('invite-form')).toHaveCount(0)
  const inviting = page.getByTestId('hub-action').filter({ hasText: 'Invite a user' })
  await expect(inviting.getByTestId('hub-badge')).toHaveText('Hub')
  await inviting.click()
  const managing = page.getByRole('dialog', { name: 'Managing users' })
  await expect(managing).toContainText('Inviting users')
  await expect(managing.getByTestId('sales-contact')).toHaveAttribute('href', 'mailto:sales@idp.test')
  await managing.getByRole('button', { name: 'Close' }).click()
  await expect(managing).toHaveCount(0)
  await expect(page.getByTestId('invite-form')).toHaveCount(0)

  await expect(page.getByTestId('plan-badge')).toHaveText('Free')
  await page.getByRole('link', { name: 'Plan', exact: true }).click()
  await expect(page).toHaveURL(`${CONSOLE}admin/plan`)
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
  // A long description beside the badge once squeezed its icon out.
  const icons = await page.getByTestId('plan-feature').getByTestId('hub-badge').locator('svg').all()
  expect(await Promise.all(icons.map(async (it) => (await it.boundingBox())?.width))).toEqual(icons.map(() => 12))
  await expect(page.getByTestId('plan-users')).toContainText(`${read.usage.MAX_USERS} of 1`)
  await expect(page.getByTestId('plan-users')).toHaveAttribute('data-state', 'danger')
  await expect(page.getByTestId('sales-contact')).toHaveAttribute('href', 'mailto:sales@idp.test')
  await page.reload()
  await expect(page.getByTestId('plan-name')).toHaveText('Free')

  await page.getByRole('link', { name: 'Sign-in policy' }).click()
  await expect(page.getByTestId('hub-banner')).toContainText('Choosing the sign-in and session policy')
  await expect(page.getByTestId('read-only-settings')).toContainText('Idle timeout, minutes')
  await expect(page.getByTestId('read-only-settings')).toContainText('Users sign in with a second factor')
  await expect(page.getByTestId('policy-form')).toHaveCount(0)
  await expect(page.getByLabel('Idle timeout, minutes')).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Save policy' })).toHaveCount(0)
  await page.getByRole('button', { name: 'Reset to the defaults' }).click()
  const reset = page.getByRole('alertdialog', { name: 'Reset the policy to the defaults?' })
  await expect(reset.getByRole('button', { name: 'Reset the policy' })).toBeEnabled()
  await reset.getByRole('button', { name: 'Cancel' }).click()
  await expect(reset).toHaveCount(0)

  await page.getByTestId('admin-nav').getByRole('link', { name: 'Services' }).click()
  await expect(page.getByRole('heading', { name: 'Connected services' })).toBeVisible()
  await expect(page.getByTestId('import-form')).toHaveCount(0)
  await page.getByTestId('hub-action').filter({ hasText: 'Connect a service' }).click()
  const services = page.getByRole('dialog', { name: 'Your own services' })
  await expect(services).toContainText('Connecting your own services')
  await services.getByRole('button', { name: 'Close' }).click()
  await expect(page.getByTestId('import-form')).toHaveCount(0)

  await page.getByTestId('signing-keys-link').click()
  await expect(page.getByTestId('signing-key')).not.toHaveCount(0)
  await expect(page.getByRole('button', { name: /^(Start|Complete) rotation$/ })).toBeVisible()
  await expect(page.getByTestId('hub-action')).toHaveCount(0)

  await card(page, FREE_SECOND_ADMIN)
  await expect(page.getByTestId('user-status')).toContainText('Invited')
  await expect(page.getByTestId('role-form')).toBeVisible()
  await expect(page.getByTestId('demotion-note')).toContainText('stays available on every plan')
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
  await page.getByRole('button', { name: 'Take the admin role away' }).click()
  await expect(page.getByTestId('user-role')).toHaveText('User')
  await expect(page.getByTestId('role-form')).toHaveCount(0)
  await expect(page.getByTestId('hub-action').filter({ hasText: 'Make admin' })).toBeVisible()
  await page.getByRole('button', { name: 'Block', exact: true }).click()
  await page.getByRole('alertdialog', { name: `Block ${FREE_SECOND_ADMIN}?` }).getByRole('button', { name: 'Block user' }).click()
  await expect(page.getByTestId('user-status')).toHaveText('Blocked')
  const unblocking = page.getByTestId('hub-action').filter({ hasText: 'Unblock' })
  await expect(unblocking).toBeVisible()
  await expect(unblocking.getByTestId('hub-badge')).toHaveCount(0)
  const unblocked = page.waitForRequest((it) => it.url().endsWith('/unblock'), { timeout: 2_000 }).then(
    () => true,
    () => false,
  )
  await unblocking.click()
  const limit = page.getByRole('dialog', { name: 'The user limit is reached' })
  await expect(limit).toContainText('as many invited and active users as the Free plan allows')
  await limit.getByRole('button', { name: 'Close' }).click()
  await expect(limit).toHaveCount(0)
  expect(await unblocked).toBe(false)
  await expect(page.getByRole('alert')).toHaveCount(0)
  await expect(page.getByTestId('user-status')).toHaveText('Blocked')

  await page.getByRole('button', { name: 'Erase user' }).click()
  await page.getByRole('alertdialog', { name: `Erase ${FREE_SECOND_ADMIN} for good?` }).getByRole('button', { name: 'Erase for good' }).click()
  await expect(page).toHaveURL(`${CONSOLE}admin/users`)
  await expect(page.getByTestId('admin-notice')).toHaveText(`${FREE_SECOND_ADMIN} is erased.`)
  await expect(page.getByTestId('user-count')).toContainText(`${read.usage.MAX_USERS - 1} of 1`)
})
