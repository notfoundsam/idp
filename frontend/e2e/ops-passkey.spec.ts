import { randomUUID } from 'node:crypto'
import { host } from './support/domain'
import { linkFromMail } from './support/mail'
import { ENROLMENT_SUBJECT, OPS, opsApi } from './support/ops'
import { virtualAuthenticator } from './support/passkey'
import { expect, test } from './support/test'

/** An operator of `ops`, put back to invited before every run by `dev-tools/e2e-invitation.sh`, whose display name is the address. */
const OPERATOR = 'operator@ops.test'

test.describe('the login of ops', () => {
  test('an operator enrols a passkey from the mailed link in the UI, logs in with it and out again', async ({ page, request }) => {
    const authenticator = await virtualAuthenticator(page)
    const link = await linkFromMail(request, { to: OPERATOR, subject: ENROLMENT_SUBJECT, path: '/enrol' })
    expect(link.startsWith(`${OPS}/enrol#token=`)).toBe(true)

    await page.goto(link)
    await expect(page.getByTestId('environment-banner')).toHaveText('Environment: local')
    expect(page.url()).toBe(`${OPS}/enrol`)
    await page.getByLabel('Name of the passkey').fill('Virtual authenticator')
    await page.getByTestId('enrol').click()
    await expect(page.getByTestId('enrolled')).toBeVisible()
    expect(await authenticator.passkeys()).toEqual([{ rpId: host('ops'), discoverable: true }])
    await page.getByTestId('to-login').click()
    await expect(page.getByTestId('login')).toBeVisible()
    expect(page.url()).toBe(`${OPS}/`)

    await page.goto(link)
    await page.getByTestId('enrol').click()
    await expect(page.getByTestId('enrol-problem')).toContainText('no longer works')
    expect(await authenticator.passkeys()).toHaveLength(1)

    await page.goto(`${OPS}/`)
    await expect(page.getByTestId('environment-banner')).toHaveText('Environment: local')
    await page.getByTestId('login').click()
    await expect(page.getByTestId('operator')).toHaveText(OPERATOR)
    const operator = JSON.parse((await opsApi(page, 'GET', '/api/session')).body) as { id: string; displayName: string }
    expect(operator.displayName).toBe(OPERATOR)
    expect((await opsApi(page, 'GET', `/api/tenants/${randomUUID()}`)).status).toBe(404)

    await page.reload()
    await expect(page.getByTestId('operator')).toHaveText(OPERATOR)

    await page.getByTestId('logout').click()
    await expect(page.getByTestId('login')).toBeVisible()
    await expect(page.getByTestId('operator')).toHaveCount(0)
    await expect(page.getByTestId('environment-banner')).toHaveText('Environment: local')
    expect((await opsApi(page, 'GET', '/api/session')).status).toBe(401)
    expect((await opsApi(page, 'GET', `/api/tenants/${randomUUID()}`)).status).toBe(401)

    await page.getByTestId('login').click()
    await expect(page.getByTestId('operator')).toHaveText(OPERATOR)
  })
})
