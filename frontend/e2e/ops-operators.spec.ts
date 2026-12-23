import type { Browser, BrowserContext, Page } from '@playwright/test'
import { randomInt } from 'node:crypto'
import { approveInUi, changeApplied, enrolAndLogInUi, OPS, opsApi, signedInOperator } from './support/ops'
import { virtualAuthenticator } from './support/passkey'
import { expect, test } from './support/test'

/** Operators of `ops`, put back to invited before every run by `dev-tools/e2e-invitation.sh`, whose display names are the addresses. */
const AUTHOR = 'changes@ops.test'
const REVIEWER = 'reviewer@ops.test'

const suffix = Array.from({ length: 8 }, () => 'abcdefghjkmnpqrstvwxyz'.charAt(randomInt(22))).join('')
/** A new operator on every run, since an address stays taken by a removed operator only until the removal. */
const NEWCOMER = { displayName: `Newcomer ${suffix}`, email: `newcomer-${suffix}@ops.test` }

const opened: BrowserContext[] = []

async function newPage(browser: Browser): Promise<Page> {
  const context = await browser.newContext()
  opened.push(context)
  return context.newPage()
}

const changeId = (page: Page) => new URL(page.url()).pathname.split('/').at(-1) ?? ''

/**
 * Who is an operator changes in the UI: one operator asks to add a newcomer and another approves, the newcomer enrols from the mail,
 * and the removal of the newcomer, which neither its author nor the newcomer approves, ends the session of the newcomer. The operators
 * of `local-operators` are approvers, and an operator added by a change is not. The last approval schedules a change, and `worker`
 * applies it `OPS_CHANGE_DELAY` later.
 */
test.describe('the operators of ops', () => {
  test.describe.configure({ mode: 'serial', timeout: 180_000 })

  let author: Page
  let reviewer: Page
  let newcomer: Page
  let newcomerId = ''
  /** Every change the spec submits, so one a failed test left waiting is withdrawn instead of approved by a later run. */
  const changes: string[] = []

  test.beforeAll(async ({ browser }) => {
    author = await newPage(browser)
    reviewer = await newPage(browser)
    newcomer = await newPage(browser)
  })

  /** A newcomer that a failed test left an operator goes, so the operators of a machine do not pile up. */
  test.afterAll(async () => {
    for (const change of changes) await opsApi(author, 'POST', `/api/operator-changes/${change}/cancel`)
    if (newcomerId !== '') {
      const asked = await opsApi(author, 'POST', '/api/operator-changes', { kind: 'REMOVE', operatorId: newcomerId })
      if (asked.status === 201) await opsApi(reviewer, 'POST', `/api/operator-changes/${(JSON.parse(asked.body) as { id: string }).id}/approve`)
    }
    for (const context of opened.splice(0)) await context.close()
  })

  test('an operator added in the UI and approved by another enrols from the mail', async ({ request }) => {
    await signedInOperator(author, request, AUTHOR)
    await signedInOperator(reviewer, request, REVIEWER)

    await author.goto(`${OPS}/operators`)
    await expect(author.getByTestId('operator-row').filter({ hasText: AUTHOR })).toHaveAttribute('data-current', 'true')
    await expect(author.getByTestId('operator-row').filter({ hasText: AUTHOR }).getByTestId('approver')).toBeVisible()
    await author.getByTestId('add-operator').click()
    await author.getByLabel('Display name').fill(NEWCOMER.displayName)
    await author.getByLabel('Email').fill(NEWCOMER.email)
    await author.getByTestId('submit-add').click()
    await author.waitForURL(new RegExp(`^${OPS}/operator-changes/[0-9a-f-]{36}$`))
    const added = changeId(author)
    changes.push(added)
    await expect(author.getByTestId('change-email')).toHaveText(NEWCOMER.email)
    await expect(author.getByTestId('own-note')).toBeVisible()
    await expect(author.getByTestId('approve')).toHaveCount(0)
    expect((await opsApi(author, 'POST', `/api/operator-changes/${added}/approve`)).status).toBe(422)

    await approveInUi(reviewer, `${OPS}/operator-changes/${added}`)
    await expect(reviewer.getByTestId('change-status')).toHaveText('SCHEDULED')
    await expect(reviewer.getByTestId('change-decided')).toContainText(REVIEWER)
    await changeApplied(reviewer, added)
    await reviewer.reload()
    await expect(reviewer.getByTestId('change-status')).toHaveText('APPROVED')

    await virtualAuthenticator(newcomer)
    await enrolAndLogInUi(newcomer, request, NEWCOMER.email)
    await expect(newcomer.getByTestId('operator')).toHaveText(NEWCOMER.displayName)
    newcomerId = (JSON.parse((await opsApi(newcomer, 'GET', '/api/session')).body) as { id: string }).id

    await reviewer.goto(`${OPS}/operators`)
    await expect(reviewer.getByTestId('operator-row').filter({ hasText: NEWCOMER.email })).toHaveAttribute('data-status', 'ACTIVE')
    await expect(reviewer.getByTestId('operator-row').filter({ hasText: NEWCOMER.email }).getByTestId('approver')).toHaveCount(0)
  })

  test('the target of a removal cannot approve it, and is logged out once another approves it', async () => {
    await author.goto(`${OPS}/operators`)
    await author.getByRole('button', { name: `Actions for ${NEWCOMER.displayName}` }).click()
    await author.getByRole('menuitem', { name: 'Remove' }).click()
    await author.getByRole('alertdialog').getByRole('button', { name: 'Submit for approval' }).click()
    await author.waitForURL(new RegExp(`^${OPS}/operator-changes/[0-9a-f-]{36}$`))
    const removal = changeId(author)
    changes.push(removal)
    await expect(author.getByTestId('own-note')).toBeVisible()

    await newcomer.goto(`${OPS}/operator-changes/${removal}`)
    await expect(newcomer.getByTestId('change-operator')).toHaveText(NEWCOMER.displayName)
    await expect(newcomer.getByTestId('target-note')).toBeVisible()
    await expect(newcomer.getByTestId('approve')).toHaveCount(0)
    await expect(newcomer.getByTestId('reject')).toHaveCount(0)
    const refused = await opsApi(newcomer, 'POST', `/api/operator-changes/${removal}/approve`)
    expect(refused.status).toBe(403)
    expect(JSON.parse(refused.body)).toEqual({ error: 'approver_required' })

    await approveInUi(reviewer, `${OPS}/operator-changes/${removal}`)
    await expect(reviewer.getByTestId('change-status')).toHaveText('SCHEDULED')
    newcomerId = ''
    expect((await opsApi(newcomer, 'GET', '/api/session')).status).toBe(200)
    await changeApplied(reviewer, removal)

    await newcomer.getByTestId('nav-operators').click()
    await expect(newcomer.getByTestId('login')).toBeVisible()
    await expect(newcomer.getByTestId('operator')).toHaveCount(0)
    expect((await opsApi(newcomer, 'GET', '/api/session')).status).toBe(401)
    await newcomer.getByTestId('login').click()
    await expect(newcomer.getByTestId('login-problem')).toContainText('does not log in')

    await reviewer.goto(`${OPS}/operators`)
    await expect(reviewer.getByTestId('operator-row').filter({ hasText: NEWCOMER.email })).toHaveAttribute('data-status', 'REMOVED')
  })
})
