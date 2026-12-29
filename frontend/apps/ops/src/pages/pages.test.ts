import { afterEach, describe, expect, test, vi } from 'vitest'
import {
  changeOf,
  chooseFrom,
  CLOSED_HOURS,
  clickInDialog,
  clickTestId,
  dialogText,
  fakeCredentials,
  fill,
  inBody,
  listedTenantOf,
  LOGIN_OPTIONS,
  ENROLMENT_OPTIONS,
  operatorOf,
  operatorsWith,
  OTHER,
  refused,
  requestOf,
  SESSION,
  settle,
  signedInAt,
  submitForm,
  TENANT_ID,
  tenantOf,
  text,
} from '../testing'

afterEach(() => {
  document.body.replaceChildren()
})

const testIds = (testId: string) => inBody(`[data-testid="${testId}"]`)
const exists = (testId: string) => testIds(testId).length > 0
const closeDialog = async () => {
  inBody<HTMLButtonElement>('[role="dialog"] button[aria-label="Close"]')[0]?.click()
  await settle()
}
const grant = (feature: string) => inBody<HTMLInputElement>(`[data-testid="grant-${feature}"]`)[0] as HTMLInputElement
const valueOf = (selector: string) => document.body.querySelector<HTMLInputElement>(selector)?.value

describe('the tenant requests', () => {
  test('list the waiting ones first and lead to each', async () => {
    const page = await signedInAt('/')
    page.answer('listRequests', {
      requests: [
        requestOf({ id: 'r-approved', status: 'APPROVED', companyName: 'Older Inc' }),
        requestOf({ id: 'r-pending', companyName: 'Newer Inc', approvals: [] }),
        requestOf({ id: 'r-rejected', status: 'REJECTED', companyName: 'Gone Inc' }),
      ],
      next: null,
    })
    await page.start()
    expect(testIds('request-row').map((it) => it.dataset.status)).toEqual(['PENDING', 'APPROVED', 'REJECTED'])
    expect(testIds('request-row')[0]?.textContent).toContain('0 of 1')
    expect(testIds('request-row')[0]?.textContent).toContain('2026-12-20 09:15 UTC')
    page.answer('getRequest', requestOf({ id: 'r-pending' }))
    await clickTestId('request-link')
    expect(page.router.currentRoute.value.fullPath).toBe('/requests/r-pending')
  })

  test('go on with the older ones, and keep those shown when that fails', async () => {
    const next = { before: '2026-12-01T00:00:00Z', beforeId: 'r1' }
    const page = await signedInAt('/')
    page.answer('listRequests', { requests: [requestOf({ id: 'r1', status: 'APPROVED' })], next }, refused(503), {
      requests: [requestOf({ id: 'r0', status: 'APPROVED' })],
      next: null,
    })
    await page.start()
    await clickTestId('more-requests')
    expect(testIds('requests-problem')[0]?.textContent).toContain('went wrong')
    expect(testIds('request-row')).toHaveLength(1)
    await clickTestId('more-requests')
    expect(page.called('listRequests').map((it) => it.args)).toEqual([[undefined, undefined], [undefined, next], [undefined, next]])
    expect(testIds('request-row')).toHaveLength(2)
    expect(exists('requests-problem')).toBe(false)
    expect(exists('more-requests')).toBe(false)
  })

  test('a list that does not load says so', async () => {
    const page = await signedInAt('/')
    page.answer('listRequests', refused(503))
    await page.start()
    expect(testIds('requests-problem')[0]?.textContent).toContain('went wrong')
  })

  test('a session that ended on any call brings back the login on the same page', async () => {
    const page = await signedInAt('/operators')
    page.answer('listOperators', refused(401))
    page.answer('listOperatorChanges', refused(401))
    await page.start()
    expect(exists('login')).toBe(true)
    expect(exists('operator')).toBe(false)
    expect(page.router.currentRoute.value.fullPath).toBe('/operators')
  })
})

describe('the tenants', () => {
  const inUse = ['REQUESTED', 'APPROVED', 'PROVISIONING', 'ACTIVE', 'SUSPENDED']
  const empty = { tenants: [], next: null }

  test('are one click away and lead to each', async () => {
    const page = await signedInAt('/')
    page.answer('listRequests', { requests: [], next: null })
    page.answer('listTenants', { tenants: [listedTenantOf(), listedTenantOf({ id: 't2', name: 'Bare', address: null, products: [] })], next: null })
    page.answer('getTenant', tenantOf())
    await page.start()
    await clickTestId('nav-tenants')
    expect(page.called('listTenants')[0]?.args[0]).toEqual({ search: undefined, statuses: inUse, plan: undefined })
    const [first, second] = testIds('tenant-row').map((it) => it.textContent)
    for (const shown of ['Acme Corp', 'acme.idp.test', 'ACTIVE', 'FREE', 'Wiki', '2026-12-20 09:15 UTC']) expect(first).toContain(shown)
    expect(second).toContain('None')
    await clickTestId('tenant-link')
    expect(page.router.currentRoute.value.fullPath).toBe(`/tenants/${TENANT_ID}`)
    expect(testIds('tenant-address')[0]?.textContent).toBe('acme.idp.test')
  })

  test('are narrowed by a search, a status and a plan, which the address of the page keeps', async () => {
    const page = await signedInAt('/tenants')
    page.answer('listTenants', empty, empty, empty, empty, empty)
    await page.start()
    expect(exists('no-tenants')).toBe(true)
    fill('#tenant-search', ' 5cq ')
    await submitForm('[data-testid="tenant-filter"]')
    fill('#tenant-status-filter', 'OFFBOARDING')
    await settle()
    fill('#tenant-plan-filter', 'HUB')
    await settle()
    expect(page.router.currentRoute.value.query).toEqual({ search: '5cq', status: 'OFFBOARDING', plan: 'HUB' })
    fill('#tenant-status-filter', 'ALL')
    await settle()
    expect(page.called('listTenants').map((it) => it.args[0])).toEqual([
      { search: undefined, statuses: inUse, plan: undefined },
      { search: '5cq', statuses: inUse, plan: undefined },
      { search: '5cq', statuses: ['OFFBOARDING'], plan: undefined },
      { search: '5cq', statuses: ['OFFBOARDING'], plan: 'HUB' },
      { search: '5cq', statuses: [], plan: 'HUB' },
    ])
  })

  test('opened from an address with filters show them, and an unknown one counts as none', async () => {
    const page = await signedInAt('/tenants?search=acme&status=GONE&plan=FREE')
    page.answer('listTenants', empty)
    await page.start()
    expect(page.called('listTenants')[0]?.args[0]).toEqual({ search: 'acme', statuses: inUse, plan: 'FREE' })
    expect(valueOf('#tenant-search')).toBe('acme')
  })

  test('go on page by page', async () => {
    const next = { before: '2026-12-01T00:00:00Z', beforeId: 't1' }
    const page = await signedInAt('/tenants')
    page.answer('listTenants', { tenants: [listedTenantOf({ id: 't1' })], next }, { tenants: [listedTenantOf({ id: 't0' })], next: null })
    await page.start()
    await clickTestId('more-tenants')
    expect(page.called('listTenants')[1]?.args[1]).toEqual(next)
    expect(testIds('tenant-row')).toHaveLength(2)
    expect(exists('more-tenants')).toBe(false)
  })

  test('that do not load say so', async () => {
    const page = await signedInAt('/tenants')
    page.answer('listTenants', refused(503))
    await page.start()
    expect(testIds('tenants-problem')[0]?.textContent).toContain('went wrong')
    expect(exists('no-tenants')).toBe(false)
  })
})

describe('a tenant request', () => {
  test('of another operator is approved after a confirmation and read anew', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1' }))
    page.answer('listOperators', operatorsWith(true))
    page.answer('approveRequest', 'empty')
    page.answer('getRequest', requestOf({ id: 'r1', status: 'APPROVED', tenantId: TENANT_ID, approvals: [{ operator: SESSION.id, operatorName: SESSION.displayName, approvedAt: '2026-12-21T10:00:00Z' }], decidedBy: SESSION.id, decidedByName: SESSION.displayName, decidedAt: '2026-12-21T10:00:00Z' }))
    page.answer('getTenant', tenantOf())
    await page.start()
    expect(testIds('request-contact')[0]?.textContent).toBe('***@acme.test')
    expect(testIds('entitlements')[0]?.textContent).toContain('Now (no tenant yet)')
    expect(testIds('entitlements-plan')[0]?.textContent).toContain('HUB')
    await clickTestId('approve')
    expect(dialogText()).toContain('cannot be taken back')
    expect(page.called('approveRequest')).toHaveLength(0)
    await clickInDialog('Approve')
    expect(page.called('approveRequest')[0]?.args).toEqual(['r1'])
    expect(testIds('request-status')[0]?.textContent).toBe('APPROVED')
    expect(testIds('request-decided')[0]?.textContent).toContain('Olga Operator')
    expect(exists('decision')).toBe(false)
    expect(testIds('request-tenant')[0]?.textContent?.trim()).toBe('Acme Corp')
  })

  test('of the operator themselves offers no approval, only to withdraw it', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1', author: SESSION.id, authorName: SESSION.displayName }))
    page.answer('cancelRequest', 'empty')
    page.answer('getRequest', requestOf({ id: 'r1', status: 'CANCELLED' }))
    await page.start()
    expect(exists('approve')).toBe(false)
    expect(exists('reject')).toBe(false)
    expect(testIds('own-note')[0]?.textContent).toContain('other operators approve')
    await clickTestId('cancel')
    await clickInDialog('Withdraw')
    expect(page.called('cancelRequest')[0]?.args).toEqual(['r1'])
    expect(testIds('request-status')[0]?.textContent).toBe('CANCELLED')
  })

  test('of a run of the CLI names the IAM identity it came from', async () => {
    const cli = 'arn:aws:sts::123456789012:assumed-role/idp-cli/run'
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1', author: cli, authorName: null }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(testIds('request-author')[0]?.textContent).toBe(cli)
    expect(exists('approve')).toBe(true)
  })

  test('approved once by the operator waits for the others', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ requiredApprovals: 2, approvals: [{ operator: SESSION.id, operatorName: SESSION.displayName, approvedAt: '2026-12-21T10:00:00Z' }] }))
    await page.start()
    expect(exists('approve')).toBe(false)
    expect(testIds('approved-note')[0]?.textContent).toContain('1 more approval.')
    expect(testIds('request-approvals')[0]?.textContent).toContain('1 of 2')
  })

  test('a refused approval is shown in the confirmation and changes nothing', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1' }))
    page.answer('listOperators', operatorsWith(true))
    page.answer('approveRequest', refused(422))
    await page.start()
    await clickTestId('approve')
    await clickInDialog('Approve')
    expect(dialogText()).toContain('you are its author or its target')
    expect(page.called('getRequest')).toHaveLength(1)
  })

  test('is rejected with a reason', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1' }))
    page.answer('rejectRequest', refused(409), 'empty')
    page.answer('getRequest', requestOf({ id: 'r1', status: 'REJECTED', reason: 'Unknown customer' }))
    await page.start()
    await clickTestId('reject')
    expect(document.getElementById('reason-hint')?.textContent).toBe('Stays with the request, never in the journal')
    fill('#reason', '  Unknown customer ')
    await submitForm('#reject-form')
    expect(testIds('reject-problem')[0]?.textContent).toContain('Someone changed this first')
    await submitForm('#reject-form')
    expect(page.called('rejectRequest').map((it) => it.args)).toEqual([
      ['r1', 'Unknown customer'],
      ['r1', 'Unknown customer'],
    ])
    expect(testIds('request-reason')[0]?.textContent).toBe('Unknown customer')
  })

  test('a reopened rejection starts with no reason and no problem', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1' }))
    page.answer('rejectRequest', refused(409))
    await page.start()
    await clickTestId('reject')
    fill('#reason', 'Unknown customer')
    await submitForm('#reject-form')
    expect(exists('reject-problem')).toBe(true)
    await closeDialog()
    expect(document.getElementById('reject-form')).toBeNull()
    await clickTestId('reject')
    expect(valueOf('#reason')).toBe('')
    expect(exists('reject-problem')).toBe(false)
  })

  test('of other entitlements sets the target beside the tenant now and when submitted', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer(
      'getRequest',
      requestOf({ kind: 'ENTITLEMENTS', tenantId: TENANT_ID, companyName: null, subdomain: null, contactMask: null, from: { plan: 'FREE', grants: ['GROUPS'], overrides: { MAX_USERS: 50 }, products: [] }, to: { plan: 'HUB', grants: [], overrides: {}, products: [] } }),
    )
    page.answer('getTenant', tenantOf())
    await page.start()
    const head = inBody('[data-testid="entitlements"] thead th').map((it) => it.textContent?.trim())
    expect(head).toEqual(['Entitlement', 'When submitted', 'Now', 'Requested'])
    const plan = testIds('entitlements-plan')[0]
    expect(plan?.textContent).toContain('FREE')
    expect(plan?.classList).toContain('comparison__row--differs')
    expect(testIds('entitlements-overrides')[0]?.textContent).toContain('MAX_USERS = 50')
  })

  test('that does not exist says so', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', refused(404))
    await page.start()
    expect(testIds('request-problem')[0]?.textContent).toContain('no longer exists')
  })
})

describe('a new tenant request', () => {
  test('sends the tenant, its first admin and its entitlements, then shows the request', async () => {
    const page = await signedInAt('/requests/new')
    page.answer('requestTenant', { id: 'r-new' })
    page.answer('getRequest', requestOf({ id: 'r-new' }))
    await page.start()
    fill('#company', ' Acme Corp ')
    fill('#contact', 'first@acme.test')
    grant('CUSTOM_SUBDOMAIN').click()
    grant('GROUPS').click()
    await settle()
    fill('#subdomain', 'acme')
    fill('#max-users', '25')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenant')[0]?.args[0]).toEqual({
      companyName: 'Acme Corp',
      customerRef: null,
      subdomain: 'acme',
      contact: 'first@acme.test',
      plan: 'FREE',
      grants: ['CUSTOM_SUBDOMAIN', 'GROUPS'],
      overrides: { MAX_USERS: 25 },
    })
    expect(page.router.currentRoute.value.fullPath).toBe('/requests/r-new')
  })

  test('on HUB shows every feature as part of the plan, grants none of them and needs a subdomain', async () => {
    const page = await signedInAt('/requests/new')
    page.answer('requestTenant', { id: 'r-new' })
    page.answer('getRequest', requestOf({ id: 'r-new' }))
    await page.start()
    expect(exists('subdomain-generated')).toBe(true)
    expect(inBody('#subdomain')).toHaveLength(0)
    grant('GROUPS').click()
    fill('#company', 'Acme')
    fill('#contact', 'first@acme.test')
    fill('#plan', 'HUB')
    await settle()
    expect(grant('GROUPS')).toMatchObject({ checked: true, disabled: true })
    expect(grant('CUSTOM_SUBDOMAIN')).toMatchObject({ checked: true, disabled: true })
    expect(inBody<HTMLInputElement>('#subdomain')[0]?.required).toBe(true)
    for (const refused of ['ab', 'Acme', 't-acme', 'ac--me', 'acme-', '1acme']) {
      fill('#subdomain', refused)
      await submitForm('[data-testid="tenant-request-form"]')
      expect(inBody('#subdomain-error'), refused).toHaveLength(1)
    }
    expect(page.called('requestTenant')).toHaveLength(0)
    fill('#subdomain', 'acme-2')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenant')[0]?.args[0]).toMatchObject({ subdomain: 'acme-2', plan: 'HUB', grants: [] })
  })

  test('that goes back to FREE keeps the grants chosen before and drops the subdomain', async () => {
    const page = await signedInAt('/requests/new')
    page.answer('requestTenant', { id: 'r-new' })
    page.answer('getRequest', requestOf({ id: 'r-new' }))
    await page.start()
    grant('GROUPS').click()
    fill('#company', 'Acme')
    fill('#contact', 'first@acme.test')
    fill('#plan', 'HUB')
    await settle()
    fill('#subdomain', 'acme')
    fill('#plan', 'FREE')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenant')[0]?.args[0]).toMatchObject({ subdomain: null, plan: 'FREE', grants: ['GROUPS'] })
  })

  test('refused with a subdomain of its own names the likely reason', async () => {
    const page = await signedInAt('/requests/new')
    page.answer('requestTenant', refused(422))
    await page.start()
    fill('#company', 'Acme')
    fill('#contact', 'first@acme.test')
    fill('#plan', 'HUB')
    await settle()
    fill('#subdomain', 'demo')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(testIds('submit-problem')[0]?.textContent).toContain('taken or reserved')
  })

  test('a refused request stays on the form and says so', async () => {
    const page = await signedInAt('/requests/new')
    page.answer('requestTenant', refused(422))
    await page.start()
    fill('#company', 'Acme')
    fill('#contact', 'first@acme.test')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(testIds('submit-problem')[0]?.textContent).toContain('refused this request')
    expect(page.router.currentRoute.value.fullPath).toBe('/requests/new')
  })

  test('a limit that is no whole number is not sent', async () => {
    const page = await signedInAt('/requests/new')
    await page.start()
    fill('#company', 'Acme')
    fill('#contact', 'first@acme.test')
    fill('#max-users', '-1')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenant')).toHaveLength(0)
    expect(text()).toContain('A whole number')
  })

  test('of other entitlements starts from what the tenant holds and sends the whole target', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}/entitlements`)
    page.answer('getTenant', tenantOf())
    page.answer('requestTenantEntitlements', { id: 'r-ent' })
    page.answer('getRequest', requestOf({ id: 'r-ent' }))
    page.answer('getTenant', tenantOf())
    await page.start()
    expect(inBody<HTMLSelectElement>('#plan')[0]?.value).toBe('FREE')
    expect(inBody<HTMLInputElement>('[data-testid="grant-GROUPS"]')[0]?.checked).toBe(true)
    expect(inBody<HTMLInputElement>('#max-users')[0]?.value).toBe('50')
    expect(exists('company')).toBe(false)
    fill('#plan', 'HUB')
    fill('#max-users', '')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenantEntitlements')[0]?.args).toEqual([TENANT_ID, { plan: 'HUB', grants: [], overrides: {} }])
  })

  test('of a new admin invitation sends the address alone', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}/admin-reinvite`)
    page.answer('getTenant', tenantOf())
    page.answer('requestAdminReinvite', { id: 'r-re' })
    page.answer('getRequest', requestOf({ id: 'r-re', kind: 'REINVITE', to: null }))
    await page.start()
    expect(text()).toContain('see the runbook first')
    expect(inBody('#plan')).toHaveLength(0)
    fill('#contact', 'new-admin@acme.test')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestAdminReinvite')[0]?.args).toEqual([TENANT_ID, 'new-admin@acme.test'])
  })
})

describe('a tenant', () => {
  test('that is active is suspended after a confirmation and read anew, and leads to its requests', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}`)
    page.answer('getTenant', tenantOf(), tenantOf({ status: 'SUSPENDED' }))
    page.answer('suspendTenant', 'empty')
    await page.start()
    expect(exists('resume')).toBe(false)
    expect(exists('request-reinvite')).toBe(true)
    await clickTestId('suspend')
    await clickInDialog('Suspend')
    expect(page.called('suspendTenant')[0]?.args).toEqual([TENANT_ID])
    expect(testIds('tenant-status')[0]?.textContent).toBe('SUSPENDED')
    expect(exists('resume')).toBe(true)
    expect(exists('offboard')).toBe(true)
    expect(exists('request-reinvite')).toBe(false)
    page.answer('getTenant', tenantOf({ status: 'SUSPENDED' }))
    await clickTestId('request-entitlements')
    expect(page.router.currentRoute.value.fullPath).toBe(`/tenants/${TENANT_ID}/entitlements`)
  })

  test('that is suspended resumes or starts offboarding, which can be cancelled', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}`)
    page.answer('getTenant', tenantOf({ status: 'SUSPENDED' }), tenantOf({ status: 'OFFBOARDING', offboardingAfter: '2027-01-22T00:00:00Z' }))
    page.answer('offboardTenant', 'empty')
    page.answer('cancelOffboarding', 'empty')
    page.answer('getTenant', tenantOf({ status: 'SUSPENDED' }))
    await page.start()
    await clickTestId('offboard')
    expect(dialogText()).toContain('backups included')
    await clickInDialog('Start offboarding')
    expect(testIds('tenant-offboarding-after')[0]?.textContent).toBe('2027-01-22 00:00 UTC')
    await clickTestId('cancel-offboarding')
    await clickInDialog('Cancel offboarding')
    expect(page.called('cancelOffboarding')[0]?.args).toEqual([TENANT_ID])
    expect(testIds('tenant-status')[0]?.textContent).toBe('SUSPENDED')
  })

  test('a refused action is shown in its confirmation', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}`)
    page.answer('getTenant', tenantOf({ status: 'SUSPENDED' }))
    page.answer('resumeTenant', refused(422))
    await page.start()
    await clickTestId('resume')
    await clickInDialog('Resume')
    expect(dialogText()).toContain('not in a state that allows it')
    expect(page.called('getTenant')).toHaveLength(1)
  })

  test('in another state offers no lifecycle action', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}`)
    page.answer('getTenant', tenantOf({ status: 'PROVISIONING', provisioningStep: 'SCHEMA' }))
    await page.start()
    expect(exists('no-lifecycle')).toBe(true)
    expect(exists('request-entitlements')).toBe(false)
    expect(text()).toContain('SCHEMA')
  })

  test('that does not exist says so', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}`)
    page.answer('getTenant', refused(404))
    await page.start()
    expect(testIds('tenant-problem')[0]?.textContent).toContain('no longer exists')
  })
})

describe('the operators', () => {
  function listed(page: Awaited<ReturnType<typeof signedInAt>>) {
    page.answer('listOperators', {
      operators: [
        operatorOf({ id: SESSION.id, displayName: SESSION.displayName, email: 'olga@ops.test' }),
        operatorOf({ addedVia: 'REQUEST' }),
        operatorOf({ id: 'gone', displayName: 'Gone Operator', email: 'gone@ops.test', status: 'REMOVED' }),
        operatorOf({ id: 'new', displayName: 'Nina New', email: 'nina@ops.test', status: 'INVITED', invitedUntil: '2026-12-24T10:00:00Z' }),
      ],
    })
    page.answer('listOperatorChanges', { changes: [changeOf({ id: 'c-done', status: 'APPROVED' }), changeOf({ id: 'c-wait' })] })
  }

  test('list every operator with status and how added, and the changes waiting first', async () => {
    const page = await signedInAt('/operators')
    listed(page)
    await page.start()
    const rows = testIds('operator-row')
    expect(rows.map((it) => it.dataset.status)).toEqual(['ACTIVE', 'ACTIVE', 'REMOVED', 'INVITED'])
    expect(rows[0]?.dataset.current).toBe('true')
    expect(rows[0]?.textContent).toContain('Break-glass')
    expect(rows[1]?.textContent).toContain('Operator change')
    expect(rows[3]?.textContent).toContain('2026-12-24 10:00 UTC')
    expect(rows[2]?.querySelector('button[aria-label]')).toBeNull()
    expect(testIds('change-row').map((it) => it.dataset.status)).toEqual(['PENDING', 'APPROVED'])
  })

  test('a list that does not load says so', async () => {
    const page = await signedInAt('/operators')
    page.answer('listOperators', refused(503))
    page.answer('listOperatorChanges', { changes: [] })
    await page.start()
    expect(testIds('operators-problem')[0]?.textContent).toContain('went wrong')
  })

  test('a refused re-enrolment is shown in its confirmation and leads nowhere', async () => {
    const page = await signedInAt('/operators')
    listed(page)
    page.answer('submitOperatorChange', refused(409))
    await page.start()
    await chooseFrom(`Actions for ${OTHER.displayName}`, 'Re-enrol')
    await clickInDialog('Submit for approval')
    expect(dialogText()).toContain('Someone changed this first')
    expect(page.router.currentRoute.value.fullPath).toBe('/operators')
  })

  test('an addition is submitted from a dialog and shows the change', async () => {
    const page = await signedInAt('/operators')
    listed(page)
    page.answer('submitOperatorChange', refused(409), { id: 'c-new' })
    page.answer('getOperatorChange', changeOf({ id: 'c-new', author: SESSION.id }))
    await page.start()
    await clickTestId('add-operator')
    fill('#display-name', ' Nina New ')
    fill('#email', 'nina@ops.test')
    await submitForm('#add-form')
    expect(testIds('add-problem')[0]?.textContent).toContain('Someone changed this first')
    await submitForm('#add-form')
    expect(page.called('submitOperatorChange')[1]?.args[0]).toEqual({ kind: 'ADD', displayName: 'Nina New', email: 'nina@ops.test' })
    expect(page.router.currentRoute.value.fullPath).toBe('/operator-changes/c-new')
  })

  test.each([
    ['Re-enrol', 'REENROL', 'new enrolment link goes to anton@ops.test'],
    ['Remove', 'REMOVE', 'can no longer log in'],
  ] as const)('%s is asked for after a confirmation', async (item, kind, consequence) => {
    const page = await signedInAt('/operators')
    listed(page)
    page.answer('submitOperatorChange', { id: 'c-new' })
    page.answer('getOperatorChange', changeOf({ id: 'c-new', kind, operatorId: OTHER.id, operatorName: OTHER.displayName }))
    await page.start()
    await chooseFrom(`Actions for ${OTHER.displayName}`, item)
    expect(dialogText()).toContain(consequence)
    expect(page.called('submitOperatorChange')).toHaveLength(0)
    await clickInDialog('Submit for approval')
    expect(page.called('submitOperatorChange')[0]?.args[0]).toEqual({ kind, operatorId: OTHER.id })
    expect(page.router.currentRoute.value.fullPath).toBe('/operator-changes/c-new')
  })
})

describe('an operator change', () => {
  test('is approved by another operator after a confirmation', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', changeOf({ id: 'c1' }), changeOf({ id: 'c1', status: 'APPROVED', decidedBy: SESSION.id, decidedByName: SESSION.displayName, decidedAt: '2026-12-21T11:00:00Z' }))
    page.answer('approveOperatorChange', 'empty')
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(testIds('change-email')[0]?.textContent).toBe('nina@ops.test')
    await clickTestId('approve')
    await clickInDialog('Approve')
    expect(page.called('approveOperatorChange')[0]?.args).toEqual(['c1'])
    expect(testIds('change-status')[0]?.textContent).toBe('APPROVED')
    expect(exists('decision')).toBe(false)
  })

  test('a refused approval is shown in the confirmation and changes nothing', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', changeOf({ id: 'c1' }))
    page.answer('approveOperatorChange', refused(422))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    await clickTestId('approve')
    await clickInDialog('Approve')
    expect(dialogText()).toContain('you are its author or its target')
    expect(page.called('getOperatorChange')).toHaveLength(1)
  })

  test('about the operator themselves offers them no decision', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', changeOf({ kind: 'REMOVE', operatorId: SESSION.id, operatorName: SESSION.displayName, displayName: null, email: null }))
    await page.start()
    expect(exists('approve')).toBe(false)
    expect(exists('reject')).toBe(false)
    expect(testIds('target-note')[0]?.textContent).toContain('about you')
  })

  test('of the operator themselves is withdrawn, never approved', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', changeOf({ id: 'c1', author: SESSION.id }), changeOf({ id: 'c1', status: 'CANCELLED' }))
    page.answer('cancelOperatorChange', 'empty')
    await page.start()
    expect(exists('approve')).toBe(false)
    await clickTestId('cancel')
    await clickInDialog('Withdraw')
    expect(page.called('cancelOperatorChange')[0]?.args).toEqual(['c1'])
    expect(testIds('change-status')[0]?.textContent).toBe('CANCELLED')
  })

  test('is rejected with a reason', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', changeOf({ id: 'c1' }), changeOf({ id: 'c1', status: 'REJECTED', reason: 'Wrong address' }))
    page.answer('rejectOperatorChange', 'empty')
    await page.start()
    await clickTestId('reject')
    expect(document.getElementById('reason-hint')?.textContent).toBe('Stays with the change, never in the journal')
    fill('#reason', 'Wrong address')
    await submitForm('#reject-form')
    expect(page.called('rejectOperatorChange')[0]?.args).toEqual(['c1', 'Wrong address'])
    expect(testIds('change-reason')[0]?.textContent).toBe('Wrong address')
  })

  test('that does not exist says so', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', refused(404))
    await page.start()
    expect(testIds('change-problem')[0]?.textContent).toContain('no longer exists')
  })
})

describe('the approvers', () => {
  test('are marked in the list of operators with the time they became one', async () => {
    const page = await signedInAt('/operators')
    page.answer('listOperators', {
      operators: [operatorOf({ approverSince: '2026-12-02T09:30:00Z' }), operatorOf({ id: 'plain', displayName: 'Petra Plain', approver: false, approverSince: null })],
    })
    page.answer('listOperatorChanges', { changes: [] })
    await page.start()
    const rows = testIds('operator-row')
    expect(rows[0]?.querySelector('[data-testid="approver"]')?.textContent).toContain('since 2026-12-02 09:30 UTC')
    expect(rows[1]?.querySelector('[data-testid="approver"]')).toBeNull()
  })

  test.each([
    ['Make approver', 'GRANT_APPROVER', operatorOf({ approver: false, approverSince: null }), 'needs every other active approver'],
    ['Revoke approver', 'REVOKE_APPROVER', operatorOf(), 'no longer approves'],
  ] as const)('%s is asked for after a confirmation', async (item, kind, operator, consequence) => {
    const page = await signedInAt('/operators')
    page.answer('listOperators', { operators: [operator] })
    page.answer('listOperatorChanges', { changes: [] })
    page.answer('submitOperatorChange', { id: 'c-new' })
    page.answer('getOperatorChange', changeOf({ id: 'c-new', kind, operatorId: OTHER.id, operatorName: OTHER.displayName }))
    await page.start()
    await chooseFrom(`Actions for ${OTHER.displayName}`, item)
    expect(dialogText()).toContain(consequence)
    await clickInDialog('Submit for approval')
    expect(page.called('submitOperatorChange')[0]?.args[0]).toEqual({ kind, operatorId: OTHER.id })
    expect(page.router.currentRoute.value.fullPath).toBe('/operator-changes/c-new')
  })

  test('an invited operator who is no approver cannot be made one before enrolling', async () => {
    const page = await signedInAt('/operators')
    page.answer('listOperators', { operators: [operatorOf({ status: 'INVITED', approver: false, approverSince: null })] })
    page.answer('listOperatorChanges', { changes: [] })
    await page.start()
    await expect(chooseFrom(`Actions for ${OTHER.displayName}`, 'Make approver')).rejects.toThrow('No item "Make approver"')
  })

  test('only an approver is offered the approval, with the approvals the request needs now', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1', requiredApprovals: 3 }))
    page.answer('listOperators', operatorsWith(false))
    await page.start()
    expect(testIds('needed-note')[0]?.textContent).toContain('It needs 3 approvals now.')
    expect(exists('approve')).toBe(false)
    expect(testIds('not-approver-note')[0]?.textContent).toContain('Only approvers approve')
    expect(exists('reject')).toBe(true)
  })

  test('operators that do not load still offer the approval, and ops answers one by anyone but an approver with its refusal', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', changeOf({ id: 'c1' }))
    page.answer('listOperators', refused(503))
    page.answer('approveOperatorChange', refused(403, 'approver_required'))
    await page.start()
    expect(exists('not-approver-note')).toBe(false)
    expect(exists('reject')).toBe(true)
    await clickTestId('approve')
    await clickInDialog('Approve')
    expect(page.called('approveOperatorChange')[0]?.args).toEqual(['c1'])
    expect(dialogText()).toContain('Only an approver approves')
  })

  test('approving a change says that it is scheduled and may be vetoed, a new tenant that it applies at once', async () => {
    const change = await signedInAt('/operator-changes/c1')
    change.answer('getOperatorChange', changeOf({ id: 'c1' }))
    change.answer('listOperators', operatorsWith(true))
    await change.start()
    await clickTestId('approve')
    expect(dialogText()).toContain('schedules the change')
    document.body.replaceChildren()
    const request = await signedInAt('/requests/r1')
    request.answer('getRequest', requestOf({ id: 'r1' }))
    request.answer('listOperators', operatorsWith(true))
    await request.start()
    await clickTestId('approve')
    expect(dialogText()).toContain('applies the request at once')
  })
})

describe('a scheduled change', () => {
  const BERLIN = { ...CLOSED_HOURS, openNow: true, nextOpening: null }
  const scheduled = (overrides: Parameters<typeof changeOf>[0] = {}) =>
    changeOf({
      id: 'c1',
      status: 'SCHEDULED',
      approvals: [{ operator: SESSION.id, operatorName: SESSION.displayName, approvedAt: '2026-12-23T10:00:00Z' }],
      decidedBy: SESSION.id,
      decidedByName: SESSION.displayName,
      decidedAt: '2026-12-23T10:00:00Z',
      effectiveAt: '2026-12-24T10:00:00Z',
      ...overrides,
    })

  test('says when it takes effect in UTC and in the zone of the working hours, and offers only the veto', async () => {
    const page = await signedInAt('/operator-changes/c1', { hours: BERLIN })
    page.answer('getOperatorChange', scheduled())
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(testIds('change-status')[0]?.textContent).toBe('SCHEDULED')
    expect(testIds('effective-at')[0]?.textContent).toBe('2026-12-24 10:00 UTC (2026-12-24 11:00 Europe/Berlin)')
    expect(testIds('change-effective')[0]?.textContent).toBe('2026-12-24 10:00 UTC (2026-12-24 11:00 Europe/Berlin)')
    expect(exists('approve')).toBe(false)
    expect(exists('reject')).toBe(false)
    expect(exists('cancel')).toBe(false)
    expect(exists('veto')).toBe(true)
  })

  test('is vetoed with a reason, and then names who vetoed it and why', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer(
      'getOperatorChange',
      scheduled(),
      scheduled({ status: 'VETOED', vetoedBy: SESSION.id, vetoedByName: SESSION.displayName, vetoedAt: '2026-12-23T12:00:00Z', vetoReason: 'Not agreed' }),
    )
    page.answer('listOperators', operatorsWith(false))
    page.answer('vetoOperatorChange', 'empty')
    await page.start()
    await clickTestId('veto')
    expect(dialogText()).toContain('A veto is final')
    expect(document.getElementById('veto-reason-hint')?.textContent).toBe('Stays with the change, never in the journal')
    const confirm = () => inBody<HTMLButtonElement>('[data-testid="confirm-veto"]')[0]
    expect(confirm()?.disabled).toBe(true)
    fill('#veto-reason', ' Not agreed ')
    await settle()
    expect(confirm()?.disabled).toBe(false)
    fill('#veto-reason', '   ')
    await settle()
    expect(confirm()?.disabled).toBe(true)
    expect(page.called('vetoOperatorChange')).toHaveLength(0)
    fill('#veto-reason', ' Not agreed ')
    await submitForm('#veto-form')
    expect(page.called('vetoOperatorChange')[0]?.args).toEqual(['c1', 'Not agreed'])
    expect(testIds('change-status')[0]?.textContent).toBe('VETOED')
    expect(testIds('change-vetoed')[0]?.textContent).toBe('Olga Operator, 2026-12-23 12:00 UTC')
    expect(testIds('change-veto-reason')[0]?.textContent).toBe('Not agreed')
    expect(exists('veto')).toBe(false)
  })

  test('a veto that came too late is shown in its confirmation', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', scheduled())
    page.answer('listOperators', operatorsWith(true))
    page.answer('vetoOperatorChange', refused(409))
    await page.start()
    await clickTestId('veto')
    fill('#veto-reason', 'Too late')
    await submitForm('#veto-form')
    expect(testIds('veto-problem')[0]?.textContent).toContain('no longer scheduled')
    expect(page.called('getOperatorChange')).toHaveLength(1)
  })

  test('a reopened veto starts with no reason and no problem', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', scheduled())
    page.answer('listOperators', operatorsWith(true))
    page.answer('vetoOperatorChange', refused(409))
    await page.start()
    await clickTestId('veto')
    fill('#veto-reason', 'Too late')
    await submitForm('#veto-form')
    expect(exists('veto-problem')).toBe(true)
    await closeDialog()
    expect(document.getElementById('veto-form')).toBeNull()
    await clickTestId('veto')
    expect(valueOf('#veto-reason')).toBe('')
    expect(exists('veto-problem')).toBe(false)
    expect(inBody<HTMLButtonElement>('[data-testid="confirm-veto"]')[0]?.disabled).toBe(true)
  })

  test('a refused veto names the bounds of the reason, and the target only for an operator change', async () => {
    const change = await signedInAt('/operator-changes/c1')
    change.answer('getOperatorChange', scheduled())
    change.answer('listOperators', operatorsWith(true))
    change.answer('vetoOperatorChange', refused(422))
    await change.start()
    await clickTestId('veto')
    fill('#veto-reason', 'No')
    await submitForm('#veto-form')
    expect(dialogText()).toContain('1 to 500 characters, and the operator a change is about cannot veto it')
    document.body.replaceChildren()
    const request = await signedInAt('/requests/r1')
    request.answer('getRequest', requestOf({ id: 'r1', kind: 'REINVITE', status: 'SCHEDULED', effectiveAt: '2026-12-24T10:00:00Z' }))
    request.answer('getTenant', tenantOf())
    request.answer('listOperators', operatorsWith(true))
    request.answer('vetoRequest', refused(422))
    await request.start()
    await clickTestId('veto')
    fill('#veto-reason', 'No')
    await submitForm('#veto-form')
    expect(dialogText()).toContain('its reason must have 1 to 500 characters.')
    expect(dialogText()).not.toContain('operator a change is about')
  })

  test('about the operator themselves offers them no veto', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', scheduled({ kind: 'REMOVE', operatorId: SESSION.id, operatorName: SESSION.displayName, displayName: null, email: null }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(exists('veto')).toBe(false)
    expect(testIds('target-note')[0]?.textContent).toContain('may veto it')
  })

  test('that failed at its time says why', async () => {
    const page = await signedInAt('/operator-changes/c1')
    page.answer('getOperatorChange', scheduled({ status: 'FAILED', failure: 'too few approvals count: 0 of 1' }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(testIds('change-failure')[0]?.textContent).toBe('too few approvals count: 0 of 1')
    expect(testIds('change-effective')[0]?.textContent).toBe('2026-12-24 10:00 UTC')
    expect(exists('veto')).toBe(false)
    expect(exists('decision')).toBe(false)
  })

  test('is listed with the time it takes effect in place of its approvals', async () => {
    const page = await signedInAt('/operators')
    page.answer('listOperators', { operators: [] })
    page.answer('listOperatorChanges', { changes: [scheduled()] })
    await page.start()
    expect(testIds('change-row')[0]?.textContent).toContain('Takes effect 2026-12-24 10:00 UTC')
  })

  test('re-invite of a tenant admin is vetoed like a change, and a failed one says why', async () => {
    const reinvite = { kind: 'REINVITE' as const, tenantId: TENANT_ID, companyName: null, subdomain: null, to: null, contactMask: null }
    const page = await signedInAt('/requests/r1')
    page.answer(
      'getRequest',
      requestOf({ id: 'r1', ...reinvite, status: 'SCHEDULED', effectiveAt: '2026-12-24T10:00:00Z' }),
      requestOf({ id: 'r1', ...reinvite, status: 'VETOED', vetoedBy: SESSION.id, vetoedByName: SESSION.displayName, vetoedAt: '2026-12-23T12:00:00Z', vetoReason: 'Wrong person' }),
    )
    page.answer('getTenant', tenantOf(), tenantOf())
    page.answer('listOperators', operatorsWith(true))
    page.answer('vetoRequest', 'empty')
    await page.start()
    expect(testIds('request-effective')[0]?.textContent).toBe('2026-12-24 10:00 UTC')
    await clickTestId('veto')
    fill('#veto-reason', 'Wrong person')
    await submitForm('#veto-form')
    expect(page.called('vetoRequest')[0]?.args).toEqual(['r1', 'Wrong person'])
    expect(testIds('request-vetoed')[0]?.textContent).toContain('Olga Operator')
    expect(testIds('request-veto-reason')[0]?.textContent).toBe('Wrong person')
    document.body.replaceChildren()
    const failed = await signedInAt('/requests/r2')
    failed.answer('getRequest', requestOf({ id: 'r2', ...reinvite, status: 'FAILED', effectiveAt: '2026-12-24T10:00:00Z', failure: 'the tenant is not active' }))
    failed.answer('getTenant', tenantOf())
    failed.answer('listOperators', operatorsWith(true))
    await failed.start()
    expect(testIds('request-failure')[0]?.textContent).toBe('the tenant is not active')
  })

  test('a scheduled request is listed with the time it takes effect', async () => {
    const page = await signedInAt('/')
    page.answer('listRequests', { requests: [requestOf({ kind: 'REINVITE', status: 'SCHEDULED', effectiveAt: '2026-12-24T10:00:00Z' })], next: null })
    await page.start()
    expect(testIds('request-row')[0]?.textContent).toContain('Takes effect 2026-12-24 10:00 UTC')
  })
})

describe('outside the working hours', () => {
  test('a banner names the next opening and the window, and a new request cannot be started', async () => {
    const page = await signedInAt('/', { hours: CLOSED_HOURS })
    page.answer('listRequests', { requests: [], next: null })
    await page.start()
    expect(testIds('next-opening')[0]?.textContent).toBe('2099-01-05 09:00 UTC (2099-01-05 10:00 Europe/Berlin)')
    expect(testIds('working-hours-closed')[0]?.textContent).toContain('10:00–15:00, MON–FRI, Europe/Berlin')
    expect(testIds('working-hours-closed')[0]?.textContent).toContain('Vetoing, rejecting and withdrawing work at any time')
    expect(inBody<HTMLButtonElement>('[data-testid="new-tenant-request"]')[0]?.disabled).toBe(true)
  })

  test('inside them shows no banner', async () => {
    const page = await signedInAt('/')
    page.answer('listRequests', { requests: [], next: null })
    await page.start()
    expect(exists('working-hours-closed')).toBe(false)
    expect(inBody<HTMLButtonElement>('[data-testid="new-tenant-request"]')[0]?.disabled).toBe(false)
  })

  test('a next opening that has passed opens the page without a reload', async () => {
    const page = await signedInAt('/', { hours: { ...CLOSED_HOURS, nextOpening: '2020-01-06T09:00:00Z' } })
    page.answer('listRequests', { requests: [], next: null })
    await page.start()
    expect(exists('working-hours-closed')).toBe(false)
  })

  test('the banner goes and the approval opens once the next opening passes, without a reload', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] })
    try {
      vi.setSystemTime(new Date('2099-01-05T08:59:50Z'))
      const page = await signedInAt('/requests/r1', { hours: CLOSED_HOURS })
      page.answer('getRequest', requestOf({ id: 'r1' }))
      page.answer('listOperators', operatorsWith(true))
      await page.start()
      expect(exists('working-hours-closed')).toBe(true)
      expect(inBody<HTMLButtonElement>('[data-testid="approve"]')[0]?.disabled).toBe(true)
      await vi.advanceTimersByTimeAsync(30_000)
      await settle()
      expect(exists('working-hours-closed')).toBe(false)
      expect(inBody<HTMLButtonElement>('[data-testid="approve"]')[0]?.disabled).toBe(false)
    } finally {
      vi.useRealTimers()
    }
  })

  test('no operator change can be submitted', async () => {
    const page = await signedInAt('/operators', { hours: CLOSED_HOURS })
    page.answer('listOperators', { operators: [operatorOf()] })
    page.answer('listOperatorChanges', { changes: [] })
    await page.start()
    expect(inBody<HTMLButtonElement>('[data-testid="add-operator"]')[0]?.disabled).toBe(true)
    await chooseFrom(`Actions for ${OTHER.displayName}`, 'Remove')
    const items = inBody('[role="menuitem"]')
    expect(items.map((it) => it.textContent?.trim())).toEqual(['Re-enrol', 'Revoke approver', 'Remove'])
    expect(items.every((it) => it.hasAttribute('data-disabled'))).toBe(true)
    expect(dialogText()).not.toContain('Ask to remove')
  })

  test('no tenant request can be submitted', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}`, { hours: CLOSED_HOURS })
    page.answer('getTenant', tenantOf())
    await page.start()
    expect(inBody<HTMLButtonElement>('[data-testid="request-entitlements"]')[0]?.disabled).toBe(true)
    expect(inBody<HTMLButtonElement>('[data-testid="request-reinvite"]')[0]?.disabled).toBe(true)
    document.body.replaceChildren()
    const form = await signedInAt('/requests/new', { hours: CLOSED_HOURS })
    await form.start()
    expect(inBody<HTMLButtonElement>('[data-testid="submit-request"]')[0]?.disabled).toBe(true)
  })

  test('an approver cannot approve, but rejects', async () => {
    const page = await signedInAt('/requests/r1', { hours: CLOSED_HOURS })
    page.answer('getRequest', requestOf({ id: 'r1' }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(inBody<HTMLButtonElement>('[data-testid="approve"]')[0]?.disabled).toBe(true)
    expect(testIds('approve-closed')[0]?.textContent).toContain('waits for the working hours')
    expect(inBody<HTMLButtonElement>('[data-testid="reject"]')[0]?.disabled).toBe(false)
  })

  test('the author withdraws, and anyone vetoes', async () => {
    const own = await signedInAt('/operator-changes/c1', { hours: CLOSED_HOURS })
    own.answer('getOperatorChange', changeOf({ id: 'c1', author: SESSION.id }))
    own.answer('listOperators', operatorsWith(true))
    await own.start()
    expect(inBody<HTMLButtonElement>('[data-testid="cancel"]')[0]?.disabled).toBe(false)
    document.body.replaceChildren()
    const scheduled = await signedInAt('/operator-changes/c2', { hours: CLOSED_HOURS })
    scheduled.answer('getOperatorChange', changeOf({ id: 'c2', status: 'SCHEDULED', effectiveAt: '2026-12-24T10:00:00Z' }))
    scheduled.answer('listOperators', operatorsWith(false))
    await scheduled.start()
    expect(inBody<HTMLButtonElement>('[data-testid="veto"]')[0]?.disabled).toBe(false)
  })
})

describe('my passkeys', () => {
  const passkey = (id: string, label: string | null) => ({ id, label, createdAt: '2026-12-01T08:00:00Z', lastUsedAt: null, backedUp: false })

  test('the last one cannot be removed', async () => {
    const page = await signedInAt('/me/passkeys')
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop')] })
    await page.start()
    expect(testIds('passkey-row')[0]?.textContent).toContain('Laptop')
    expect(testIds('passkey-row')[0]?.querySelector('button[aria-label]')).toBeNull()
    expect(exists('last-passkey')).toBe(true)
  })

  test('a list that does not load says so', async () => {
    const page = await signedInAt('/me/passkeys')
    page.answer('listOwnPasskeys', refused(503))
    await page.start()
    expect(testIds('passkeys-problem')[0]?.textContent).toContain('went wrong')
  })

  test('a refused removal is shown in its confirmation and keeps the passkey', async () => {
    const page = await signedInAt('/me/passkeys')
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop'), passkey('p2', null)] })
    page.answer('removeOwnPasskey', refused(422))
    await page.start()
    await chooseFrom('Actions for Unnamed passkey', 'Remove')
    await clickInDialog('Remove')
    expect(dialogText()).toContain('it is your last one')
    expect(page.called('listOwnPasskeys')).toHaveLength(1)
    expect(testIds('passkey-row')).toHaveLength(2)
  })

  test('another one is removed after a confirmation', async () => {
    const page = await signedInAt('/me/passkeys')
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop'), passkey('p2', null)] }, { passkeys: [passkey('p1', 'Laptop')] })
    page.answer('removeOwnPasskey', 'empty')
    await page.start()
    await chooseFrom('Actions for Unnamed passkey', 'Remove')
    expect(dialogText()).toContain('every other session of yours ends')
    expect(testIds('approvals-voided')[0]?.textContent).toContain('stops counting')
    await clickInDialog('Remove')
    expect(page.called('removeOwnPasskey')[0]?.args).toEqual(['p2'])
    expect(testIds('passkey-row')).toHaveLength(1)
  })

  test('a new one follows a passkey login of the same session, the step-up', async () => {
    const authenticator = fakeCredentials()
    const page = await signedInAt('/me/passkeys', { credentials: authenticator.credentials })
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop')] }, { passkeys: [passkey('p1', 'Laptop'), passkey('p2', 'Phone')] })
    page.answer('loginOptions', LOGIN_OPTIONS)
    page.answer('login', SESSION)
    page.answer('ownPasskeyOptions', ENROLMENT_OPTIONS)
    page.answer('addOwnPasskey', { id: 'p2' })
    await page.start()
    fill('#passkey-label', 'Phone')
    await submitForm('form')
    expect(page.calls.map((it) => it.operation).slice(3)).toEqual(['loginOptions', 'login', 'ownPasskeyOptions', 'addOwnPasskey', 'listOwnPasskeys'])
    expect(authenticator.asked.get).toHaveLength(1)
    expect(authenticator.asked.create).toHaveLength(1)
    expect(page.called('addOwnPasskey')[0]?.args[0]).toMatchObject({ label: 'Phone' })
    expect(exists('passkey-added')).toBe(true)
    expect(testIds('passkey-row')).toHaveLength(2)
  })

  test('a step-up answered with the passkey of another operator creates nothing and says so', async () => {
    const authenticator = fakeCredentials()
    const page = await signedInAt('/me/passkeys', { credentials: authenticator.credentials })
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop')] })
    page.answer('loginOptions', LOGIN_OPTIONS)
    page.answer('login', OTHER)
    await page.start()
    await submitForm('form')
    expect(testIds('add-passkey-problem')[0]?.textContent).toContain('belongs to another operator')
    expect(page.called('ownPasskeyOptions')).toHaveLength(0)
    expect(authenticator.asked.create).toHaveLength(0)
  })

  test('a dismissed step-up creates nothing', async () => {
    const authenticator = fakeCredentials({ cancel: true })
    const page = await signedInAt('/me/passkeys', { credentials: authenticator.credentials })
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop')] })
    page.answer('loginOptions', LOGIN_OPTIONS)
    await page.start()
    await submitForm('form')
    expect(testIds('add-passkey-problem')[0]?.textContent).toContain('not used')
    expect(page.called('ownPasskeyOptions')).toHaveLength(0)
    expect(authenticator.asked.create).toHaveLength(0)
  })

  test('a refusal of the new passkey says so', async () => {
    const page = await signedInAt('/me/passkeys')
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop')] })
    page.answer('loginOptions', LOGIN_OPTIONS)
    page.answer('login', SESSION)
    page.answer('ownPasskeyOptions', refused(403, 'reauthentication_required'))
    await page.start()
    await submitForm('form')
    expect(testIds('add-passkey-problem')[0]?.textContent).toContain('Log in with your passkey again')
    expect(page.called('addOwnPasskey')).toHaveLength(0)
  })

  test('a browser without passkeys cannot add one', async () => {
    const page = await signedInAt('/me/passkeys', { credentials: null })
    page.answer('listOwnPasskeys', { passkeys: [passkey('p1', 'Laptop')] })
    await page.start()
    expect(inBody<HTMLButtonElement>('[data-testid="add-passkey"]')[0]?.disabled).toBe(true)
  })
})

describe('the navigation', () => {
  test('leads to each section of a signed-in operator', async () => {
    const page = await signedInAt('/')
    page.answer('listRequests', { requests: [], next: null })
    page.answer('listOperators', { operators: [] })
    page.answer('listOperatorChanges', { changes: [] })
    page.answer('listOwnPasskeys', { passkeys: [] })
    await page.start()
    expect(exists('no-requests')).toBe(true)
    await clickTestId('nav-operators')
    expect(page.router.currentRoute.value.name).toBe('operators')
    expect(exists('no-changes')).toBe(true)
    await clickTestId('nav-passkeys')
    expect(page.router.currentRoute.value.name).toBe('my-passkeys')
  })

  test('an unknown path goes to the requests', async () => {
    const page = await signedInAt('/nowhere')
    page.answer('listRequests', { requests: [], next: null })
    await page.start()
    expect(page.router.currentRoute.value.name).toBe('requests')
  })
})
