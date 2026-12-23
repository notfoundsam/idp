import { afterEach, describe, expect, test } from 'vitest'
import {
  changeOf,
  chooseFrom,
  clickInDialog,
  clickTestId,
  dialogText,
  fakeCredentials,
  fill,
  inBody,
  LOGIN_OPTIONS,
  ENROLMENT_OPTIONS,
  operatorOf,
  OTHER,
  refused,
  requestOf,
  SESSION,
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

describe('the tenant requests', () => {
  test('list the waiting ones first and lead to each', async () => {
    const page = await signedInAt('/')
    page.answer('listRequests', {
      requests: [
        requestOf({ id: 'r-approved', status: 'APPROVED', companyName: 'Older Inc' }),
        requestOf({ id: 'r-pending', companyName: 'Newer Inc', approvals: [] }),
        requestOf({ id: 'r-rejected', status: 'REJECTED', companyName: 'Gone Inc' }),
      ],
    })
    await page.start()
    expect(testIds('request-row').map((it) => it.dataset.status)).toEqual(['PENDING', 'APPROVED', 'REJECTED'])
    expect(testIds('request-row')[0]?.textContent).toContain('0 of 1')
    expect(testIds('request-row')[0]?.textContent).toContain('2026-12-20 09:15 UTC')
    page.answer('getRequest', requestOf({ id: 'r-pending' }))
    await clickTestId('request-link')
    expect(page.router.currentRoute.value.fullPath).toBe('/requests/r-pending')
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

describe('a tenant request', () => {
  test('of another operator is approved after a confirmation and read anew', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer('getRequest', requestOf({ id: 'r1' }))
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

  test('of other entitlements sets the target beside the tenant now and when submitted', async () => {
    const page = await signedInAt('/requests/r1')
    page.answer(
      'getRequest',
      requestOf({ kind: 'ENTITLEMENTS', tenantId: TENANT_ID, companyName: null, subdomain: null, contactMask: null, from: { plan: 'FREE', grants: ['GROUPS'], overrides: { MAX_USERS: 50 } }, to: { plan: 'HUB', grants: [], overrides: {} } }),
    )
    page.answer('getTenant', tenantOf())
    await page.start()
    const head = inBody('[data-testid="entitlements"] thead th').map((it) => it.textContent?.trim())
    expect(head).toEqual(['Entitlement', 'When submitted', 'Now', 'Requested'])
    const plan = testIds('entitlements-plan')[0]
    expect(plan?.textContent).toContain('FREE')
    expect(plan?.classList).toContain('entitlements__row--differs')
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
    fill('#subdomain', 'acme')
    fill('#contact', 'first@acme.test')
    fill('#plan', 'HUB')
    ;(inBody<HTMLInputElement>('[data-testid="grant-GROUPS"]')[0] as HTMLInputElement).click()
    fill('#max-users', '25')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenant')[0]?.args[0]).toEqual({
      companyName: 'Acme Corp',
      customerRef: null,
      subdomain: 'acme',
      contact: 'first@acme.test',
      plan: 'HUB',
      grants: ['GROUPS'],
      overrides: { MAX_USERS: 25 },
    })
    expect(page.router.currentRoute.value.fullPath).toBe('/requests/r-new')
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
    expect(page.called('requestTenantEntitlements')[0]?.args).toEqual([TENANT_ID, { plan: 'HUB', grants: ['GROUPS'], overrides: {} }])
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
    page.answer('listRequests', { requests: [] })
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
    page.answer('listRequests', { requests: [] })
    await page.start()
    expect(page.router.currentRoute.value.name).toBe('requests')
  })
})
