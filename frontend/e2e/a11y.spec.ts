import type { Locator, Page } from '@playwright/test'
import { expectAccessible } from './support/axe'
import { acceptInvitation, ACME, ALICE, atConsole, AXE_ADMIN, CONSOLE, enrollTotp, enterLogin } from './support/login'
import { expect, test } from './support/test'

/** Opens the menu of the button [name], on a background of its own, or its items run into the text of the page below. */
async function expectMenu(page: Page, name: string | RegExp) {
  await page.getByRole('button', { name }).first().click()
  const menu = page.getByRole('menu')
  await expect(menu).toBeVisible()
  await expect(menu).toHaveCSS('background-color', 'rgb(255, 255, 255)')
  await expect(menu).toHaveCSS('border-top-width', '1px')
  await expectAccessible(page)
  await page.keyboard.press('Escape')
  await expect(menu).toHaveCount(0)
}

/** Checks that [select] keeps no native look, which Safari draws with a height of its own beside the inputs. Chromium shows no difference in height. */
async function expectOwnSelect(select: Locator) {
  await expect(select).toHaveCSS('appearance', 'none')
  await expect(select).toHaveCSS('background-image', /linear-gradient/)
}

test.describe('axe', () => {
  test('finds nothing serious or critical on the steps of the sign-in that ask for the email and the password', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.getByLabel('Email or username')).toBeVisible()
    await expectAccessible(page)

    await enterLogin(page, ALICE.login)
    await expect(page.getByLabel('Password')).toBeVisible()
    await expectAccessible(page)
  })

  test('fails a page with a button that has no name', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.getByLabel('Email or username')).toBeVisible()
    await page.evaluate(() => document.querySelector('main')?.append(document.createElement('button')))
    await expect(expectAccessible(page)).rejects.toThrow(/button-name \(critical\)/)
  })

  test('fails a page with an element that the styles of its class do not reach', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.getByLabel('Email or username')).toBeVisible()
    await page.evaluate(() => {
      const bare = document.createElement('div')
      bare.className = 'card-page__card'
      document.body.append(bare)
    })
    await expect(expectAccessible(page)).rejects.toThrow(/misses \.card-page__card/)
  })

  test('finds nothing serious or critical on the sign-in methods, every page of an admin and a dialog', async ({ page, request }) => {
    await acceptInvitation(page, request, AXE_ADMIN)
    await enrollTotp(page)
    await atConsole(page, AXE_ADMIN)
    await expect(page.getByTestId('overview-number').first()).toBeVisible()
    await expectAccessible(page)
    await page.getByRole('link', { name: 'Sign-in methods' }).click()
    await expect(page.getByTestId('totp-status')).toBeVisible()
    await expectAccessible(page)
    await expectMenu(page, 'Account menu')

    await page.getByRole('link', { name: 'Sessions' }).click()
    await expect(page.getByTestId('session').first()).toBeVisible()
    await expectAccessible(page)

    await page.getByTestId('admin-nav').getByRole('link', { name: 'Users' }).click()
    await expect(page.getByTestId('user-count')).toBeVisible()
    await expect(page.getByTestId('listed-user').first()).toBeVisible()
    await expectAccessible(page)
    await page.getByRole('checkbox', { name: 'Select everyone on the page' }).check()
    await expect(page.getByRole('button', { name: /^Give access to/ })).toBeVisible()
    await expectAccessible(page)
    await page.getByRole('button', { name: 'Invite a user' }).click()
    await expect(page.getByRole('dialog', { name: 'Invite a user' })).toBeVisible()
    await expectOwnSelect(page.getByRole('dialog').getByRole('combobox'))
    await expectAccessible(page)
    await page.getByRole('dialog').getByRole('button', { name: 'Close' }).click()
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await page.getByLabel('Email or username').fill(ALICE.login)
    await page.getByRole('button', { name: 'Find' }).click()
    await expect(page.getByTestId('found-user')).toBeVisible()
    await expectAccessible(page)

    await page.getByTestId('found-user').getByRole('link').click()
    await expect(page.getByTestId('user-login')).toHaveText(ALICE.login)
    await expect(page.getByTestId('user-status')).toBeVisible()
    await expectAccessible(page)

    await page.getByTestId('admin-nav').getByRole('link', { name: 'Services' }).click()
    await expect(page.getByTestId('service-provider-item').first()).toBeVisible()
    await expectAccessible(page)
    await expectMenu(page, /^Actions for/)

    await page.getByTestId('admin-nav').getByRole('link', { name: 'Groups' }).click()
    await expect(page.getByTestId(/^(group-item|no-groups)$/).first()).toBeVisible()
    await expectAccessible(page)

    await page.getByRole('link', { name: 'Directory sync' }).click()
    await expect(page.getByTestId(/^(directory-token|no-directory-tokens)$/).first()).toBeVisible()
    await expectAccessible(page)

    await page.getByTestId('admin-nav').getByRole('link', { name: 'Services' }).click()
    await page.getByTestId('signing-keys-link').click()
    await expect(page.getByTestId('signing-key').first()).toBeVisible()
    await expectAccessible(page)

    await page.getByRole('link', { name: 'Audit log' }).click()
    await expect(page.getByTestId(/^(audit-entry|no-audit-entries)$/).first()).toBeVisible()
    await expectAccessible(page)

    await page.getByRole('link', { name: 'Sign-in policy' }).click()
    await expect(page.getByLabel('Idle timeout, minutes')).toBeVisible()
    await expectAccessible(page)

    await page.getByRole('link', { name: 'Plan', exact: true }).click()
    await expect(page).toHaveURL(`${CONSOLE}admin/plan`)
    await expect(page.getByTestId('plan-feature')).toHaveCount(7)
    await expectAccessible(page)
  })
})
