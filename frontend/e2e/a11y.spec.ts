import { expectAccessible } from './support/axe'
import { acceptInvitation, ACME, ALICE, atConsole, AXE_ADMIN, CONSOLE, enrollTotp, enterLogin } from './support/login'
import { expect, test } from './support/test'

test.describe('axe', () => {
  test('finds nothing serious or critical on the steps of the sign-in that ask for the email and the password', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.getByLabel('Email')).toBeVisible()
    await expectAccessible(page)

    await enterLogin(page, ALICE.login)
    await expect(page.getByLabel('Password')).toBeVisible()
    await expectAccessible(page)
  })

  test('fails a page with a button that has no name', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.getByLabel('Email')).toBeVisible()
    await page.evaluate(() => document.querySelector('main')?.append(document.createElement('button')))
    await expect(expectAccessible(page)).rejects.toThrow(/button-name \(critical\)/)
  })

  test('finds nothing serious or critical on the sign-in methods and the pages of an admin', async ({ page, request }) => {
    await acceptInvitation(page, request, AXE_ADMIN)
    await enrollTotp(page)
    await atConsole(page, AXE_ADMIN)
    await expect(page.getByTestId('totp-status')).toBeVisible()
    await expectAccessible(page)

    await page.getByRole('link', { name: 'Users' }).click()
    await expect(page.getByTestId('user-count')).toBeVisible()
    await expectAccessible(page)
    await page.getByLabel('Email address').fill(ALICE.login)
    await page.getByRole('button', { name: 'Find' }).click()
    await expect(page.getByTestId('found-user')).toBeVisible()
    await expectAccessible(page)

    await page.getByTestId('found-user').getByRole('link').click()
    await expect(page.getByTestId('user-email')).toHaveText(ALICE.login)
    await expect(page.getByTestId('user-status')).toBeVisible()
    await expectAccessible(page)

    await page.getByRole('link', { name: 'Policy' }).click()
    await expect(page.getByLabel('Idle timeout, minutes')).toBeVisible()
    await expectAccessible(page)

    await page.getByRole('link', { name: 'Plan', exact: true }).click()
    await expect(page).toHaveURL(`${CONSOLE}admin/plan`)
    await expect(page.getByTestId('plan-feature')).toHaveCount(3)
    await expectAccessible(page)
  })
})
