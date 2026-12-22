import { randomUUID } from 'node:crypto'
import { host } from './support/domain'
import { linkFromMail } from './support/mail'
import { ENROLMENT_SUBJECT, enrolOperator, OPS, opsApi, opsLogin } from './support/ops'
import { virtualAuthenticator } from './support/passkey'
import { expect, test } from './support/test'

/** An operator of `ops`, put back to invited before every run by `dev-tools/e2e-invitation.sh`, whose display name is the address. */
const OPERATOR = 'operator@ops.test'

test.describe('the login of ops', () => {
  test('an operator enrols a passkey of ops from the mailed link, logs in with it and out again', async ({ page, request }) => {
    const authenticator = await virtualAuthenticator(page)
    const link = await linkFromMail(request, { to: OPERATOR, subject: ENROLMENT_SUBJECT, path: '/enrol' })
    expect(link.startsWith(`${OPS}/enrol#token=`)).toBe(true)

    await enrolOperator(page, request, OPERATOR)
    expect(await authenticator.passkeys()).toEqual([{ rpId: host('ops'), discoverable: true }])
    const token = new URL(link).hash.replace(/^#token=/, '')
    expect((await opsApi(page, 'POST', '/api/enrolment/options', { token })).status).toBe(422)
    expect((await opsApi(page, 'GET', '/api/session')).status).toBe(401)
    expect((await opsApi(page, 'GET', `/api/tenants/${randomUUID()}`)).status).toBe(401)

    const login = await opsLogin(page)
    expect(login.status).toBe(200)
    const operator = JSON.parse(login.body) as { id: string; displayName: string }
    expect(operator.displayName).toBe(OPERATOR)
    expect(JSON.parse((await opsApi(page, 'GET', '/api/session')).body)).toEqual(operator)
    expect((await opsApi(page, 'GET', `/api/tenants/${randomUUID()}`)).status).toBe(404)

    expect((await opsApi(page, 'DELETE', '/api/session')).status).toBe(204)
    expect((await opsApi(page, 'GET', '/api/session')).status).toBe(401)
    expect((await opsApi(page, 'GET', `/api/tenants/${randomUUID()}`)).status).toBe(401)
    expect((await opsLogin(page)).status).toBe(200)
    expect((await opsApi(page, 'GET', '/api/environment')).body).toBe('{"label":"local"}')
  })
})
