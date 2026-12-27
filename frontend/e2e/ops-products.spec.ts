import type { Browser, BrowserContext, Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { host } from './support/domain'
import { ACME, acceptInvitation, atConsole, enrollTotp } from './support/login'
import { approveInUi, OPS, opsApi, signedInOperator } from './support/ops'
import { callAsProduct } from './support/product'
import { authnRequest, samlResponseOf, serveAcs } from './support/saml'
import { expect, test } from './support/test'

/** Operators of `ops`, put back to invited before every run by `dev-tools/e2e-invitation.sh`. */
const AUTHOR = 'publisher@ops.test'
const APPROVER = 'curator@ops.test'

const opened: BrowserContext[] = []

async function newPage(browser: Browser): Promise<Page> {
  const context = await browser.newContext()
  opened.push(context)
  return context.newPage()
}

/**
 * A product is registered in the UI, approved by another operator and vetoed in its delay. No product comes of it, since one is never
 * removed and each run would leave another. That a change takes effect is proven by the tests of `worker`. The backend of the seeded
 * product then calls the API, and leaves one user in `acme` on every run, since a product removes nobody from a tenant.
 */
test.describe('the products of ops', () => {
  test.describe.configure({ mode: 'serial' })

  let author: Page
  let approver: Page
  let submitted = ''

  test.beforeAll(async ({ browser }) => {
    author = await newPage(browser)
    approver = await newPage(browser)
  })

  test.afterAll(async () => {
    if (submitted !== '') {
      await opsApi(author, 'POST', `/api/catalog-changes/${submitted}/cancel`)
      await opsApi(author, 'POST', `/api/catalog-changes/${submitted}/veto`, { reason: 'Left by a failed test' })
    }
    for (const context of opened.splice(0)) await context.close()
  })

  test('a product waits for another operator and for the delay, and a veto stops it', async ({ request }) => {
    test.setTimeout(120_000)
    await signedInOperator(author, request, AUTHOR)
    await signedInOperator(approver, request, APPROVER)
    const name = `Board ${randomBytes(4).toString('hex')}`
    const entityId = `https://${name.replace(' ', '-').toLowerCase()}.example`

    await author.goto(`${OPS}/products`)
    await expect(author.getByTestId('product-link').filter({ hasText: 'Handbook' })).toHaveCount(1)
    await author.getByTestId('register-product').click()
    await author.getByLabel('Name', { exact: true }).fill(name)
    await author.getByLabel('Entity ID').fill(`${entityId}/saml`)
    await author.getByLabel('ACS URL').fill(`${entityId}/acs`)
    await author.getByTestId('attribute-EMAIL').check()
    await author.getByTestId('submit-product').click()
    await author.waitForURL(new RegExp(`^${OPS}/catalog-changes/[0-9a-f-]{36}$`))
    submitted = new URL(author.url()).pathname.split('/').at(-1) ?? ''
    await expect(author.getByTestId('change-entity-id')).toHaveText(`${entityId}/saml`)
    await expect(author.getByTestId('own-note')).toBeVisible()
    await expect(author.getByTestId('approve')).toHaveCount(0)

    await approveInUi(approver, `${OPS}/catalog-changes/${submitted}`)
    await expect(approver.getByTestId('change-status')).toHaveText('SCHEDULED')

    await author.reload()
    await author.getByTestId('veto').click()
    const dialog = author.getByRole('dialog')
    await dialog.getByLabel('Reason').fill('The address is not the one the team gave')
    await dialog.getByRole('button', { name: 'Veto' }).click()
    await expect(author.getByTestId('change-status')).toHaveText('VETOED')

    await author.goto(`${OPS}/products`)
    await expect(author.getByTestId('product-link').filter({ hasText: 'Handbook' })).toHaveCount(1)
    await expect(author.getByTestId('product-link').filter({ hasText: name })).toHaveCount(0)
  })

  test('the backend of a product creates a user, who accepts the invitation and signs in to it until it lets them go', async ({
    page,
    request,
  }) => {
    await author.getByTestId('product-link').filter({ hasText: 'Handbook' }).click()
    await expect(author.getByTestId('product-key')).toHaveCount(1)
    const product = (await author.getByTestId('product-id').textContent()) ?? ''
    const email = `reader-${randomBytes(4).toString('hex')}@acme.test`

    expect((await callAsProduct(request, product, 'PUT', '/users', { email }, `https://${host('globex')}`)).status()).toBe(401)
    const created = await callAsProduct(request, product, 'PUT', '/users', { email, name: 'Rita Reader' })
    expect(created.status()).toBe(201)
    const { subject, status } = (await created.json()) as { subject: string; status: string }
    expect(status).toBe('INVITED')

    await acceptInvitation(page, request, email)
    await enrollTotp(page)
    await atConsole(page, email)
    const again = await callAsProduct(request, product, 'PUT', '/users', { email })
    expect(again.status()).toBe(200)
    expect(await again.json()).toEqual({ subject, status: 'ACTIVE' })

    const handbook = { entityId: `https://${host('handbook')}/saml`, acs: `https://${host('handbook')}/acs` }
    await serveAcs(page, handbook)
    const [posted] = await Promise.all([page.waitForRequest(handbook.acs), page.goto(authnRequest(ACME, handbook).url)])
    const xml = samlResponseOf(posted)
    expect(xml).toContain('urn:oasis:names:tc:SAML:2.0:status:Success')
    expect(xml).toContain(`>${subject}<`)

    expect((await callAsProduct(request, product, 'DELETE', `/users/${subject}`)).status()).toBe(204)
    const [refused] = await Promise.all([
      page.waitForResponse((it) => it.url().startsWith(`${ACME}/saml/resume/`)),
      page.goto(authnRequest(ACME, handbook).url),
    ])
    expect(refused.status()).toBe(403)
  })
})
