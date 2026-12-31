import type { Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { invite } from './support/admin'
import {
  acceptInvitation,
  ACME,
  ADMIN_USER,
  ALICE,
  BOB,
  atConsole,
  CONSOLE,
  enrollTotp,
  enterLogin,
  enterPassword,
  enterRecoveryCode,
  newBrowser,
  newPassword,
  sentToLogin,
  sessionCookie,
} from './support/login'
import { linkFromMail, mailIds } from './support/mail'
import { expect, test } from './support/test'

const CARD = /\/console\/admin\/users\/[0-9a-f-]{36}$/

/** The policy `acme` starts with locally, which the other specs rely on: a second factor for users, no passkeys required. */
const POLICY = { mfaForUsers: true, passkeyRequired: false, sessionIdleSeconds: 1800, sessionAbsoluteSeconds: 43200 }

async function adminStatus(page: Page, path: string): Promise<number> {
  return page.evaluate(async (target) => (await fetch(target, { headers: { Accept: 'application/json' } })).status, path)
}

/** Through the API with the session of the page, so a test that fails halfway leaves the policy of `acme` as it found it. */
async function restorePolicy(page: Page): Promise<number> {
  return page.evaluate(async (policy) => {
    const csrf = document.cookie
      .split('; ')
      .find((it) => it.startsWith('__Host-csrf='))
      ?.slice('__Host-csrf='.length)
    const read = await fetch('/api/admin/policy')
    const saved = await fetch('/api/admin/policy', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', 'If-Match': read.headers.get('ETag') ?? '', 'X-CSRF-Token': csrf ?? '' },
      body: JSON.stringify(policy),
    })
    return saved.status
  }, POLICY)
}

async function card(page: Page) {
  await page.reload()
  await expect(page.getByTestId('user-login')).toBeVisible()
}

/** One admin, invited anew before every run, who manages a user invited by the test itself, and then the policy. */
test.describe.serial('an admin of the tenant', () => {
  let password = ''
  let codes: string[] = []

  test('finds users by the whole login, invites, changes, blocks, resets and erases one', async ({ page, request, browser }) => {
    password = await acceptInvitation(page, request, ADMIN_USER)
    codes = (await enrollTotp(page)).codes
    await atConsole(page, ADMIN_USER)

    await page.getByTestId('admin-nav').getByRole('link', { name: 'Users' }).click()
    await expect(page).toHaveURL(`${CONSOLE}admin/users`)
    await expect(page.getByRole('heading', { level: 1, name: 'Users' })).toBeVisible()
    await expect(page.getByTestId('user-count')).toContainText(/Invited and active users\s*\d+, unlimited/)
    await expect(page.getByTestId('user-limit')).toHaveCount(0)
    await expect(page.getByTestId('hub-action')).toHaveCount(0)
    await page.getByLabel('Email or username').fill(ALICE.login.toUpperCase())
    await page.getByRole('button', { name: 'Find' }).click()
    await expect(page.getByTestId('found-user')).toContainText('User')
    await expect(page.getByTestId('found-user')).toContainText('Active')
    await page.getByLabel('Email or username').fill('alice@acme')
    await page.getByRole('button', { name: 'Find' }).click()
    await expect(page.getByTestId('no-user')).toHaveText('No user has the email or username alice@acme.')
    await expect(page.getByTestId('found-user')).toHaveCount(0)

    const listed = page.getByTestId('listed-user')
    await page.getByLabel('Service', { exact: true }).selectOption({ label: 'SimpleSAMLphp' })
    await expect(listed.filter({ hasText: ALICE.login })).toContainText('Active')
    await expect(listed.filter({ hasText: BOB.login })).toHaveCount(0)
    await page.getByLabel('Role', { exact: true }).selectOption('TENANT_ADMIN')
    await expect(listed.filter({ hasText: ALICE.login })).toHaveCount(0)
    await expect(page).toHaveURL(/\?service=[0-9a-f-]{36}&role=TENANT_ADMIN$/)
    await page.getByLabel('Service', { exact: true }).selectOption({ label: 'Any' })
    await listed.getByRole('link', { name: ADMIN_USER, exact: true }).click()
    await expect(page.getByTestId('user-login')).toHaveText(ADMIN_USER)
    await page.goBack()
    await expect(page.getByLabel('Role', { exact: true })).toHaveValue('TENANT_ADMIN')

    await invite(page, ALICE.login)
    await expect(page.getByRole('dialog', { name: 'Invite a user' }).getByRole('alert')).toContainText('already has this email or username')

    const invitee = `e2e-${randomBytes(6).toString('hex')}@acme.test`
    await invite(page, invitee)
    await expect(page).toHaveURL(CARD)
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await expect(page.getByTestId('admin-notice')).toHaveText(`An invitation is on its way to ${invitee}.`)
    await expect(page.getByTestId('user-login')).toHaveText(invitee)
    await expect(page.getByTestId('user-status')).toContainText('Invited')
    await expect(page.getByTestId('user-event').filter({ hasText: 'User created' })).toHaveCount(1)
    await linkFromMail(request, { to: invitee, subject: 'You are invited', path: '/invite' })
    const first = await mailIds(request, invitee, 'You are invited')
    await page.getByRole('button', { name: 'Send the invitation again' }).click()
    await expect(page.getByTestId('admin-notice')).toContainText('A new invitation is on its way')

    const service = page.getByTestId('service-provider').filter({ hasText: 'SimpleSAMLphp' })
    await page.getByLabel('Service', { exact: true }).selectOption({ label: 'SimpleSAMLphp' })
    await page.getByRole('button', { name: 'Let them in' }).click()
    await expect(service).toContainText('Assigned directly')
    await service.getByRole('button', { name: 'Take away SimpleSAMLphp' }).click()
    await expect(service).toHaveCount(0)

    const invited = page.url()
    await page.goto(`${CONSOLE}admin/users?status=INVITED&role=USER`)
    await page.getByLabel(`Select ${invitee}`).check()
    await page.getByLabel('A service or a group').selectOption({ label: 'SimpleSAMLphp' })
    await page.getByRole('button', { name: 'Give access to 1 user' }).click()
    await expect(page.getByTestId('given')).toHaveText('1 user is assigned to SimpleSAMLphp now.')
    await page.goto(invited)
    await expect(service).toHaveCount(1)

    const user = await newBrowser(browser)
    const link = await linkFromMail(request, { to: invitee, subject: 'You are invited', path: '/invite', skip: first })
    const userPassword = newPassword()
    await user.page.goto(link)
    await user.page.getByLabel('New password').fill(userPassword)
    await user.page.getByRole('button', { name: 'Set password' }).click()
    await enrollTotp(user.page)
    await atConsole(user.page, invitee)
    await expect(user.page.getByTestId('admin-nav')).toHaveCount(0)
    await user.page.goto(`${CONSOLE}admin/users`)
    await expect(user.page.getByTestId('admins-only')).toBeVisible()
    expect(await adminStatus(user.page, '/api/admin/policy')).toBe(403)

    await card(page)
    await expect(page.getByTestId('user-status')).toHaveText('Active')
    await expect(page.getByRole('button', { name: 'Send the invitation again' })).toHaveCount(0)
    await page.getByRole('button', { name: 'Make admin' }).click()
    await expect(page.getByTestId('user-role')).toHaveText('Admin')
    await user.page.goto(CONSOLE)
    await expect(user.page.getByTestId('admin-nav')).toBeVisible()
    await page.getByRole('button', { name: 'Take the admin role away' }).click()
    await expect(page.getByTestId('user-role')).toHaveText('User')

    await page.getByRole('button', { name: 'Block', exact: true }).click()
    const blocking = page.getByRole('alertdialog', { name: `Block ${invitee}?` })
    await blocking.getByRole('button', { name: 'Block user' }).click()
    await expect(blocking).toHaveCount(0)
    await expect(page.getByTestId('user-status')).toHaveText('Blocked')
    await expect(page.getByTestId('user-event').filter({ hasText: 'User blocked' })).toHaveCount(1)
    await sentToLogin(user.page)
    await page.getByRole('button', { name: 'Unblock' }).click()
    await expect(page.getByTestId('user-status')).toHaveText('Active')

    await page.getByRole('button', { name: 'Reset MFA' }).click()
    await page.getByRole('alertdialog', { name: `Reset the factors of ${invitee}?` }).getByRole('button', { name: 'Remove their factors' }).click()
    await expect(page.getByTestId('admin-notice')).toContainText('set up new ones at their next sign-in')
    await expect(page.getByTestId('user-event').filter({ hasText: 'Second factors reset' })).toHaveCount(1)
    await user.page.goto(`${ACME}/login/`)
    await enterLogin(user.page, invitee)
    await enterPassword(user.page, userPassword)
    await expect(user.page.getByRole('button', { name: 'Set up an authenticator app' })).toBeVisible()
    await user.context.close()

    const cardUrl = page.url()
    await page.getByRole('button', { name: 'Erase user' }).click()
    const erasing = page.getByRole('alertdialog', { name: `Erase ${invitee} for good?` })
    await expect(erasing).toContainText('It cannot be undone.')
    await erasing.getByRole('button', { name: 'Erase for good' }).click()
    await expect(page).toHaveURL(`${CONSOLE}admin/users`)
    await expect(page.getByTestId('admin-notice')).toHaveText(`${invitee} is erased.`)
    await page.getByLabel('Email or username').fill(invitee)
    await page.getByRole('button', { name: 'Find' }).click()
    await expect(page.getByTestId('no-user')).toBeVisible()
    await page.goBack()
    await expect(page).toHaveURL(cardUrl)
    await expect(page.getByTestId('no-such-user')).toBeVisible()
    await expect(page.getByTestId('user-login')).toHaveCount(0)
  })

  test('saves the policy, refuses timeouts out of bounds, offers to load it again on 412, and resets it, also over a stale version', async ({ page, context }) => {
    await page.goto(`${ACME}/login/`)
    await enterLogin(page, ADMIN_USER)
    await enterPassword(page, password)
    await enterRecoveryCode(page, codes[0] ?? '')
    await atConsole(page, ADMIN_USER)
    try {
      await page.getByRole('link', { name: 'Sign-in policy' }).click()
      await expect(page).toHaveURL(`${CONSOLE}admin/policy`)
      await expect(page.getByLabel('Users sign in with a second factor')).toBeChecked()
      await expect(page.getByLabel('Everyone signs in with a passkey')).not.toBeChecked()
      await expect(page.getByLabel('Idle timeout, minutes')).toHaveValue('30')
      await expect(page.getByLabel('Session lifetime, minutes')).toHaveValue('720')
      await expect(page.getByText('Admins always sign in with a second factor')).toBeVisible()

      await page.getByLabel('Session lifetime, minutes').fill('10')
      await page.getByRole('button', { name: 'Save policy' }).click()
      await expect(page.getByRole('alert')).toContainText('from the idle timeout to 1440 minutes')
      await page.getByLabel('Session lifetime, minutes').fill('720')

      const other = await context.newPage()
      await other.goto(`${CONSOLE}admin/policy`)
      await other.getByLabel('Idle timeout, minutes').fill('25')
      await other.getByRole('button', { name: 'Save policy' }).click()
      await expect(other.getByTestId('policy-saved')).toBeVisible()
      await other.close()

      await page.getByLabel('Session lifetime, minutes').fill('600')
      const [refused] = await Promise.all([
        page.waitForResponse((it) => it.url().endsWith('/api/admin/policy') && it.request().method() === 'PUT'),
        page.getByRole('button', { name: 'Save policy' }).click(),
      ])
      expect(refused.status()).toBe(412)
      await expect(page.getByTestId('policy-conflict')).toContainText('Someone else saved the policy after you opened it')
      await expect(page.getByTestId('policy-saved')).toHaveCount(0)
      await expect(page.getByLabel('Session lifetime, minutes')).toHaveValue('600')
      await page.getByRole('button', { name: 'Load the current policy' }).click()
      await expect(page.getByTestId('policy-conflict')).toHaveCount(0)
      await expect(page.getByLabel('Idle timeout, minutes')).toHaveValue('25')
      await expect(page.getByLabel('Session lifetime, minutes')).toHaveValue('720')
      await page.getByLabel('Session lifetime, minutes').fill('600')
      await page.getByRole('button', { name: 'Save policy' }).click()
      await expect(page.getByTestId('policy-saved')).toBeVisible()
      await page.reload()
      await expect(page.getByLabel('Idle timeout, minutes')).toHaveValue('25')
      await expect(page.getByLabel('Session lifetime, minutes')).toHaveValue('600')

      await expect(page.getByTestId('hub-banner')).toHaveCount(0)
      const another = await context.newPage()
      await another.goto(`${CONSOLE}admin/policy`)
      await another.getByLabel('Idle timeout, minutes').fill('20')
      await another.getByRole('button', { name: 'Save policy' }).click()
      await expect(another.getByTestId('policy-saved')).toBeVisible()
      await another.close()

      const reset = page.getByRole('alertdialog', { name: 'Reset the policy to the defaults?' })
      await page.getByRole('button', { name: 'Reset to the defaults' }).click()
      await reset.getByRole('button', { name: 'Reset the policy' }).click()
      await expect(reset).toHaveCount(0)
      await expect(page.getByTestId('reset-conflict')).toContainText('Someone else saved the policy after you opened it')
      await page.getByRole('button', { name: 'Load the current policy' }).click()
      await expect(page.getByTestId('reset-conflict')).toHaveCount(0)
      await expect(page.getByLabel('Idle timeout, minutes')).toHaveValue('20')
      await page.getByRole('button', { name: 'Reset to the defaults' }).click()
      await reset.getByRole('button', { name: 'Reset the policy' }).click()
      await expect(page.getByTestId('policy-reset')).toBeVisible()
      await expect(page.getByLabel('Idle timeout, minutes')).toHaveValue('30')
      await expect(page.getByLabel('Session lifetime, minutes')).toHaveValue('720')
    } finally {
      expect(await restorePolicy(page)).toBe(204)
    }
  })

  test('signs out everyone of the tenant, themselves too', async ({ page, context, browser }) => {
    const user = await newBrowser(browser)
    await user.page.goto(`${ACME}/login/`)
    await enterLogin(user.page, ADMIN_USER)
    await enterPassword(user.page, password)
    await enterRecoveryCode(user.page, codes[1] ?? '')
    await atConsole(user.page, ADMIN_USER)

    await page.goto(`${ACME}/login/`)
    await enterLogin(page, ADMIN_USER)
    await enterPassword(page, password)
    await enterRecoveryCode(page, codes[2] ?? '')
    await atConsole(page, ADMIN_USER)
    await page.getByTestId('admin-nav').getByRole('link', { name: 'Users' }).click()
    await page.getByRole('button', { name: 'Sign everyone out' }).click()
    await page.getByRole('alertdialog', { name: 'Sign everyone out?' }).getByRole('button', { name: 'Sign everyone out now' }).click()
    await expect(page.getByTestId('signed-out')).toBeVisible()
    expect(await sessionCookie(context)).toBeUndefined()

    await sentToLogin(user.page)
    await user.context.close()
  })
})
