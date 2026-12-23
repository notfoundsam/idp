import type { Browser, BrowserContext, Page } from '@playwright/test'
import { randomInt } from 'node:crypto'
import { approveInUi, changeApplied, OPS, opsApi, signedInOperator } from './support/ops'
import { expect, test } from './support/test'

/** Operators of `ops`, put back to invited before every run by `dev-tools/e2e-invitation.sh`, whose display names are the addresses. */
const AUTHOR = 'vetoer@ops.test'
const APPROVER = 'scheduler@ops.test'

const suffix = () => Array.from({ length: 8 }, () => 'abcdefghjkmnpqrstvwxyz'.charAt(randomInt(22))).join('')

const opened: BrowserContext[] = []

async function newPage(browser: Browser): Promise<Page> {
  const context = await browser.newContext()
  opened.push(context)
  return context.newPage()
}

/** Submits the addition of a newcomer under a random address in the UI, and answers the id of the change the page then shows. */
async function addInUi(page: Page): Promise<string> {
  const id = suffix()
  await page.goto(`${OPS}/operators`)
  await page.getByTestId('add-operator').click()
  await page.getByLabel('Display name').fill(`Newcomer ${id}`)
  await page.getByLabel('Email').fill(`newcomer-${id}@ops.test`)
  await page.getByTestId('submit-add').click()
  await page.waitForURL(new RegExp(`^${OPS}/operator-changes/[0-9a-f-]{36}$`))
  return new URL(page.url()).pathname.split('/').at(-1) ?? ''
}

/**
 * The last approval of an operator change schedules it, and `worker` applies it `OPS_CHANGE_DELAY` later, ten seconds locally, unless
 * an operator vetoes it first. The operators of `local-operators` are approvers. The rules of who grants and revokes approvers are
 * proven by the API tests, since they depend on every approver of the machine.
 */
test.describe('a scheduled operator change', () => {
  test.describe.configure({ mode: 'serial', timeout: 180_000 })

  let author: Page
  let approver: Page
  /** Every change the spec submits, so one a failed test left waiting is withdrawn and one it applied is undone. */
  const changes: string[] = []

  test.beforeAll(async ({ browser }) => {
    author = await newPage(browser)
    approver = await newPage(browser)
  })

  /** A change a failed test left waiting stops, and a newcomer that a change added goes again, so the operators do not pile up. */
  test.afterAll(async () => {
    const operators = JSON.parse((await opsApi(author, 'GET', '/api/operators')).body) as { operators: { id: string; email: string }[] }
    for (const id of changes) {
      const change = JSON.parse((await opsApi(author, 'GET', `/api/operator-changes/${id}`)).body) as { status: string; email: string }
      if (change.status === 'PENDING') await opsApi(author, 'POST', `/api/operator-changes/${id}/cancel`)
      if (change.status === 'SCHEDULED') await opsApi(author, 'POST', `/api/operator-changes/${id}/veto`, { reason: 'Left by a failed test' })
      const newcomer = operators.operators.find((it) => it.email === change.email)
      if (change.status !== 'APPROVED' || newcomer === undefined) continue
      const asked = await opsApi(author, 'POST', '/api/operator-changes', { kind: 'REMOVE', operatorId: newcomer.id })
      if (asked.status === 201) await opsApi(approver, 'POST', `/api/operator-changes/${(JSON.parse(asked.body) as { id: string }).id}/approve`)
    }
    for (const context of opened.splice(0)) await context.close()
  })

  test('is vetoed by another operator than its approver before it takes effect', async ({ request }) => {
    await signedInOperator(author, request, AUTHOR)
    await signedInOperator(approver, request, APPROVER)

    const added = await addInUi(author)
    changes.push(added)
    await expect(author.getByTestId('needed-note')).toBeVisible()

    await approveInUi(approver, `${OPS}/operator-changes/${added}`)
    await expect(approver.getByTestId('change-status')).toHaveText('SCHEDULED')
    await expect(approver.getByTestId('effective-at')).toContainText('UTC')
    await expect(approver.getByTestId('veto')).toBeVisible()

    await author.reload()
    await expect(author.getByTestId('change-status')).toHaveText('SCHEDULED')
    await author.getByTestId('veto').click()
    const dialog = author.getByRole('alertdialog')
    await dialog.getByLabel('Reason').fill('The newcomer has not signed the contract yet')
    await dialog.getByRole('button', { name: 'Veto' }).click()
    await expect(author.getByTestId('change-status')).toHaveText('VETOED')
    await expect(author.getByTestId('change-vetoed')).toContainText(AUTHOR)
    await expect(author.getByTestId('change-veto-reason')).toHaveText('The newcomer has not signed the contract yet')
    await expect(author.getByTestId('veto')).toHaveCount(0)

    const late = await opsApi(approver, 'POST', `/api/operator-changes/${added}/veto`, { reason: 'Too late' })
    expect(late.status).toBe(409)
  })

  test('takes effect after the delay when nobody vetoes it', async () => {
    const added = await addInUi(author)
    changes.push(added)

    await approveInUi(approver, `${OPS}/operator-changes/${added}`)
    await expect(approver.getByTestId('change-status')).toHaveText('SCHEDULED')
    await changeApplied(approver, added)
    await approver.reload()
    await expect(approver.getByTestId('change-status')).toHaveText('APPROVED')
    await expect(approver.getByTestId('schedule')).toHaveCount(0)

    const email = await approver.getByTestId('change-email').textContent()
    await approver.goto(`${OPS}/operators`)
    await expect(approver.getByTestId('operator-row').filter({ hasText: email ?? '' })).toHaveAttribute('data-status', 'INVITED')
  })
})
