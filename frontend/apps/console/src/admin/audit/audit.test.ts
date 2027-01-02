import type { AuditEntry, AuditJournal } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { adminAt, adminSessions, click, consoleAt, factorsWith, hasButton, HUB, PHONE, refused, settle } from '../../testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

async function start(page: Awaited<ReturnType<typeof adminAt>>) {
  mounted = await page.start()
  return mounted
}

/** The journal of an admin whose browser asks for [languages] on a screen [width] wide. */
async function journalAt(path: string, options: { languages?: readonly string[]; width?: number }) {
  const page = await consoleAt(path, options)
  page.answer('getSessions', adminSessions())
  page.answer('getFactors', factorsWith())
  page.answer('getEntitlements', HUB)
  return page
}

const ADMIN = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'
const CAROL = '7e1f4b62-3c8d-4a90-b2e7-9d5c6a0f1e84'
const SP = '0b9f7e3c-5a1d-4c2e-8f6b-2d4a9c1e7b30'
const GROUP = 'c4a8e1d5-6b2f-4e73-a910-5f3d7c8b2e69'
const NAMES = { [ADMIN]: 'admin@acme.test', [CAROL]: 'carol@acme.test', [SP]: 'Wiki' }

const entryWith = (overrides: Partial<AuditEntry> = {}): AuditEntry => ({
  id: 'e1',
  occurredAt: '2026-11-04T09:00:00.123456Z',
  action: 'sp.settings_changed',
  actorType: 'USER',
  actorId: ADMIN,
  actorName: 'admin@acme.test',
  targetType: 'SERVICE_PROVIDER',
  targetId: SP,
  reference: null,
  ip: '192.0.2.10',
  details: { name_id_format: 'EMAIL' },
  ...overrides,
})

const BY_SYSTEM = { actorType: 'SYSTEM', actorId: null, actorName: null, ip: null } as const

const page = (entries: AuditEntry[], next: AuditJournal['next'] = null, names: AuditJournal['names'] = NAMES): AuditJournal => ({ entries, names, next })

/** What a page asks for when nothing narrows it. */
const EVERYTHING = { after: undefined, target: undefined, person: undefined, kind: undefined, from: undefined, until: undefined, reference: undefined }

const rows = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="audit-entry"]')
const headers = (wrapper: VueWrapper) => wrapper.findAll('th').map((it) => it.text())
const actions = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="audit-action"]').map((it) => it.text())
const targets = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="audit-target"]').map((it) => it.text())
const detailsOf = (wrapper: VueWrapper, row = 0) =>
  rows(wrapper)[row]?.findAll('[data-testid="audit-detail"]').map((it) => `${it.get('dt').text()}: ${it.get('dd').text()}`)

describe('the audit log', () => {
  test('says in words what happened, who did it and to what, with links to who and what is still here', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer(
      'readAuditJournal',
      page([
        entryWith(),
        entryWith({ id: 'e2', action: 'sp.user_assigned', targetType: 'USER', targetId: CAROL, details: { sp_id: SP } }),
        entryWith({ id: 'e3', action: 'login.succeeded', targetType: 'USER', targetId: ADMIN, details: { factors: 'PASSWORD,TOTP' } }),
        entryWith({ id: 'e4', ...BY_SYSTEM, action: 'saml.signing_key_created', targetType: 'SIGNING_KEY', targetId: 'k1', details: {} }),
        entryWith({ id: 'e5', actorType: 'ANONYMOUS', actorId: null, actorName: null, action: 'login.failed', targetType: null, targetId: null }),
      ]),
    )
    const wrapper = await start(journal)
    expect(journal.called('readAuditJournal')[0]?.args).toEqual([EVERYTHING])
    expect(actions(wrapper)).toEqual([
      'Settings of the service changed',
      'Access to a service given: Wiki',
      'Signed in',
      'Signing key created',
      'Failed sign-in',
    ])
    expect(targets(wrapper)).toEqual(['Wiki', 'carol@acme.test', 'the user', 'Signing key', '—'])
    const [first, second, third, fourth, fifth] = rows(wrapper)
    expect(first?.findAll('td')[2]?.get('a').attributes('href')).toBe(`/console/admin/users/${ADMIN}`)
    expect(first?.findAll('td')[2]?.text()).toBe('admin@acme.test')
    expect(first?.get('[data-testid="audit-target"] a').attributes('href')).toBe(`/console/admin/service-providers/${SP}`)
    expect(second?.get('[data-testid="audit-target"] a').attributes('href')).toBe(`/console/admin/users/${CAROL}`)
    expect(third?.find('[data-testid="audit-target"] a').exists()).toBe(false)
    expect(fourth?.findAll('td')[2]?.text()).toBe('the system')
    expect(fifth?.findAll('td')[2]?.text()).toBe('someone not signed in')
    expect(wrapper.find('[data-testid="audit-end"]').exists()).toBe(true)
    expect(hasButton(wrapper, 'Show older records')).toBe(false)
  })

  test('keeps the address, the details and the codes under the event', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer(
      'readAuditJournal',
      page(
        [
          entryWith({ action: 'login.succeeded', targetType: 'USER', targetId: CAROL, details: { factors: 'PASSWORD,TOTP', device: 'none' } }),
          entryWith({ id: 'e2', action: 'user.role_changed', targetType: 'USER', targetId: CAROL, details: { from: 'USER', to: 'TENANT_ADMIN' } }),
          entryWith({ id: 'e3', action: 'policy.changed', targetType: null, targetId: null, ip: null, details: { passkey_required: 'true' } }),
          entryWith({ id: 'e5', details: { name_id_format: 'EMAIL', signed_part: 'BOTH', signature_algorithm: 'RSA_PSS_SHA256', attributes: 'DISPLAY_NAME,EMAIL' } }),
          entryWith({ id: 'e6', details: { attributes: '' } }),
          entryWith({ id: 'e4', action: 'group.member_added', targetType: 'USER', targetId: CAROL, details: { group_id: GROUP } }),
        ],
      ),
    )
    const wrapper = await start(journal)
    expect(wrapper.findAll('details[open]')).toHaveLength(0)
    expect(rows(wrapper).map((it) => it.get('[data-testid="audit-ip"]').text())).toEqual([
      '192.0.2.10',
      '192.0.2.10',
      '—',
      '192.0.2.10',
      '192.0.2.10',
      '192.0.2.10',
    ])
    expect(detailsOf(wrapper)).toEqual(['Methods: password, authenticator app', 'device: none'])
    expect(detailsOf(wrapper, 1)).toEqual(['Before: User', 'After: Admin'])
    expect(detailsOf(wrapper, 2)).toEqual(['Passkey required: Yes'])
    expect(detailsOf(wrapper, 3)).toEqual([
      'NameID: Email address',
      'Signed part: Both',
      'Signature algorithm: RSA-PSS with SHA-256',
      'Attributes the service receives: Display name, Email address',
    ])
    expect(detailsOf(wrapper, 4)).toEqual(['Attributes the service receives: None'])
    expect(detailsOf(wrapper, 5)).toEqual([`Group: ${GROUP}`])
    expect(actions(wrapper)[5]).toBe('Added to a group')
    expect(rows(wrapper)[1]?.get('[data-testid="audit-code"]').text()).toBe('user.role_changed')
    expect(rows(wrapper)[1]?.get('[data-testid="audit-only-target"]').attributes('href')).toBe(`/console/admin/audit?person=${CAROL}`)
    expect(rows(wrapper)[2]?.find('[data-testid="audit-only-target"]').exists()).toBe(false)
  })

  test('names the changes that a user confirmed, and gives one it does not know as it is', async () => {
    const journal = await adminAt('/admin/audit')
    const details = { notices: 'TOTP_ADDED,MFA_RESET,NEWER_CHANGE' }
    journal.answer('readAuditJournal', page([entryWith({ action: 'user.notices_confirmed', targetType: 'USER', targetId: CAROL, details })]))
    const wrapper = await start(journal)

    expect(actions(wrapper)).toEqual(['Changes to sign-in methods confirmed by the user'])
    expect(detailsOf(wrapper)).toEqual(['Changes: authenticator app added, second factors reset, NEWER_CHANGE'])
  })

  test('says why a service refused a user, and gives a reason it does not know as it is', async () => {
    const journal = await adminAt('/admin/audit')
    const denied = (id: string, reason: string) => entryWith({ id, action: 'sp.login_denied', details: { reason } })
    journal.answer('readAuditJournal', page([denied('e1', 'email_missing'), denied('e2', 'newer_reason')]))
    const wrapper = await start(journal)

    expect([0, 1].map((row) => detailsOf(wrapper, row))).toEqual([
      ['Reason: the service needs an email address, and the user has none'],
      ['Reason: newer_reason'],
    ])
  })

  test('a record of somebody erased keeps the fact, names nobody and says that its address and details were removed', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('readAuditJournal', page([entryWith({ actorName: null, ip: null, details: null })], null, {}))
    const wrapper = await start(journal)
    const row = rows(wrapper)[0]
    expect(actions(wrapper)).toEqual(['Settings of the service changed'])
    expect(row?.findAll('td')[2]?.text()).toBe('a user no longer known')
    expect(row?.findAll('td')[2]?.find('a').exists()).toBe(false)
    expect(targets(wrapper)).toEqual(['Service (gone)'])
    expect(row?.get('[data-testid="audit-erased"]').text()).toBe('Removed with the data of the user who acted')
    expect(row?.find('[data-testid="audit-ip"]').exists()).toBe(false)
  })

  test('shows the code of an event that a newer release writes', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('readAuditJournal', page([entryWith({ action: 'sp.teleported' as AuditEntry['action'] })]))
    expect(actions(await start(journal))).toEqual(['sp.teleported'])
  })

  test('is a table on a wide screen, whose times stay on one line', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('readAuditJournal', page([entryWith()]))
    const wrapper = await start(journal)
    expect(wrapper.get('table caption').text()).toBe('Records')
    expect(headers(wrapper)).toEqual(['Time', 'Event', 'By', 'Target'])
    const time = rows(wrapper)[0]?.findAll('td')[0]
    expect(time?.classes()).toContain('data-list__cell--nowrap')
    expect(time?.text()).toBe(new Intl.DateTimeFormat('en', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date('2026-11-04T09:00:00.123456Z')))
  })

  test('is a card for each record on a phone, with the filters folded and the same paging', async () => {
    const journal = await journalAt('/admin/audit?kind=SERVICES', { width: PHONE })
    const cursor = { before: '2026-11-04T08:00:00.000001Z', beforeId: 'e1' }
    journal.answer('readAuditJournal', page([entryWith()], cursor), page([entryWith({ id: 'e2' })]))
    const wrapper = await start(journal)
    expect(wrapper.find('table').exists()).toBe(false)
    const filters = wrapper.get('[data-testid="journal-filters"]')
    expect(filters.element.tagName).toBe('DETAILS')
    expect(filters.attributes('open')).toBeUndefined()
    expect(filters.get('summary').text()).toMatch(/^Filters\s*1$/)
    const card = rows(wrapper)[0]
    expect(card?.element.tagName).toBe('LI')
    expect(card?.get('[data-testid="audit-ip"]').text()).toBe('192.0.2.10')

    await click(wrapper, 'Show older records')
    expect(rows(wrapper)).toHaveLength(2)
    expect(wrapper.find('[data-testid="audit-end"]').exists()).toBe(true)
  })

  test('is in Japanese with the dates, events and actors of the language', async () => {
    const journal = await journalAt(`/admin/audit?targetType=SERVICE_PROVIDER&targetId=${SP}`, { languages: ['ja'] })
    journal.answer('readAuditJournal', page([entryWith(), entryWith({ id: 'e2', ...BY_SYSTEM, targetType: null, targetId: null, details: {} })]))
    const wrapper = await start(journal)
    expect(wrapper.get('h1').text()).toBe('監査ログ')
    expect(headers(wrapper)).toEqual(['日時', 'イベント', '実行者', '対象'])
    expect(actions(wrapper)[0]).toBe('サービスの設定を変更')
    expect(rows(wrapper)[0]?.findAll('td')[0]?.text()).toBe(
      new Intl.DateTimeFormat('ja', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date('2026-11-04T09:00:00.123456Z')),
    )
    expect(wrapper.get('[data-testid="audit-filter"]').text()).toContain('1 つの対象に関する記録のみ')
    expect(wrapper.get('[data-testid="audit-filter"] a').text()).toBe('すべての記録を表示')
  })

  test('reads older pages from the cursor of the page before and keeps the ones read with their names', async () => {
    const journal = await adminAt('/admin/audit')
    const cursor = { before: '2026-11-04T08:00:00.000001Z', beforeId: 'e1' }
    journal.answer(
      'readAuditJournal',
      page([entryWith()], cursor, { [SP]: 'Wiki' }),
      page([entryWith({ id: 'e2', action: 'user.blocked', targetType: 'USER', targetId: CAROL })], null, { [CAROL]: 'carol@acme.test' }),
    )
    const wrapper = await start(journal)
    await click(wrapper, 'Show older records')
    expect(journal.called('readAuditJournal')[1]?.args).toEqual([{ ...EVERYTHING, after: cursor }])
    expect(actions(wrapper)).toEqual(['Settings of the service changed', 'User blocked'])
    expect(targets(wrapper)).toEqual(['Wiki', 'carol@acme.test'])
    expect(hasButton(wrapper, 'Show older records')).toBe(false)
  })

  test('a journal that cannot be read says so and shows no records', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('readAuditJournal', refused(503))
    const wrapper = await start(journal)
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="audit-refused"]').exists()).toBe(false)
    expect(rows(wrapper)).toHaveLength(0)
    expect(wrapper.find('[data-testid="no-audit-entries"]').exists()).toBe(false)
  })
})

describe('the filters of the audit log', () => {
  const set = (wrapper: VueWrapper, field: string, value: string) => wrapper.get(`#journal-${field}`).setValue(value)
  const narrow = async (wrapper: VueWrapper) => {
    await wrapper.get('[data-testid="journal-filters"] form').trigger('submit')
    await settle()
  }

  test('a kind and the days, both included, narrow the log and stay in the address', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('readAuditJournal', page([entryWith()]), page([]))
    const wrapper = await start(journal)
    expect(hasButton(wrapper, 'Reset')).toBe(false)
    await set(wrapper, 'kind', 'SERVICES')
    await set(wrapper, 'from', '2026-11-01')
    await set(wrapper, 'until', '2026-11-30')
    await narrow(wrapper)
    expect(journal.router.currentRoute.value.query).toEqual({ kind: 'SERVICES', from: '2026-11-01', until: '2026-11-30' })
    expect(journal.called('readAuditJournal')[1]?.args).toEqual([
      { ...EVERYTHING, kind: 'SERVICES', from: new Date(2026, 10, 1).toISOString(), until: new Date(2026, 11, 1).toISOString() },
    ])
    expect(journal.called('searchUsers')).toHaveLength(0)
    expect(wrapper.get('[data-testid="no-audit-entries"]').text()).toContain('No records.')
  })

  test('the address of a page fills the fields, and what is no kind or day is left out', async () => {
    const journal = await adminAt('/admin/audit?kind=USERS&from=2026-11-01&until=soon')
    journal.answer('readAuditJournal', page([]))
    const wrapper = await start(journal)
    expect((wrapper.get('#journal-kind').element as HTMLSelectElement).value).toBe('USERS')
    expect((wrapper.get('#journal-from').element as HTMLInputElement).value).toBe('2026-11-01')
    expect(journal.called('readAuditJournal')[0]?.args).toEqual([{ ...EVERYTHING, kind: 'USERS', from: new Date(2026, 10, 1).toISOString() }])
  })

  test('a person is found by the whole email, which never gets into the address', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('searchUsers', [{ id: CAROL, role: 'USER', status: 'ACTIVE' }])
    journal.answer('readAuditJournal', page([entryWith()]), page([entryWith({ targetType: 'USER', targetId: CAROL })]), page([entryWith()]))
    const wrapper = await start(journal)
    await set(wrapper, 'person', ' carol@acme.test ')
    await narrow(wrapper)
    expect(journal.called('searchUsers')[0]?.args[0]).toBe('carol@acme.test')
    expect(journal.router.currentRoute.value.fullPath).toBe(`/admin/audit?person=${CAROL}`)
    expect(journal.called('readAuditJournal')[1]?.args).toEqual([{ ...EVERYTHING, person: CAROL }])
    expect(wrapper.get('[data-testid="audit-filter"]').text()).toContain('Only the records about one user: carol@acme.test')

    await click(wrapper, 'Reset')
    expect(journal.router.currentRoute.value.query).toEqual({})
    expect((wrapper.get('#journal-person').element as HTMLInputElement).value).toBe('')
    expect(wrapper.find('[data-testid="audit-filter"]').exists()).toBe(false)
  })

  test('a reference is found however it was typed, and its record shows it and why the sign-in failed', async () => {
    const journal = await adminAt('/admin/audit')
    const failed = entryWith({ action: 'sp.login_failed', reference: 'K7QM-3XRD', details: { reason: 'no_request' } })
    journal.answer('readAuditJournal', page([entryWith()]), page([failed]))
    const wrapper = await start(journal)
    expect(wrapper.find('[data-testid="audit-reference"]').exists()).toBe(false)
    await set(wrapper, 'reference', ' k7qm 3xrd ')
    await narrow(wrapper)
    expect(journal.router.currentRoute.value.query).toEqual({ reference: 'K7QM-3XRD' })
    expect(journal.called('readAuditJournal')[1]?.args).toEqual([{ ...EVERYTHING, reference: 'K7QM-3XRD' }])
    expect((wrapper.get('#journal-reference').element as HTMLInputElement).value).toBe('K7QM-3XRD')
    expect(actions(wrapper)).toEqual(['Sign-in to a service failed'])
    expect(wrapper.get('[data-testid="audit-reference"]').text()).toBe('K7QM-3XRD')
    expect(detailsOf(wrapper)).toEqual(['Reason: it took too long, or its page was opened again or in another browser'])
  })

  test('a reference without a record says what the log leaves out', async () => {
    const journal = await adminAt('/admin/audit?reference=K7QM-3XRD')
    journal.answer('readAuditJournal', page([]))
    const wrapper = await start(journal)
    expect(wrapper.get('[data-testid="no-audit-entries"]').text()).toContain('No record with the reference K7QM-3XRD.')
  })

  test('what is no reference asks nothing and is named at its field until the filters are reset', async () => {
    const journal = await adminAt('/admin/audit?kind=USERS&reference=nonsense-of-theirs')
    journal.answer('readAuditJournal', page([entryWith()]), page([entryWith()]))
    const wrapper = await start(journal)
    expect(journal.called('readAuditJournal')[0]?.args).toEqual([{ ...EVERYTHING, kind: 'USERS' }])
    await set(wrapper, 'reference', 'K7QM-3XR')
    await narrow(wrapper)
    expect(wrapper.get('#journal-reference-error').text()).toContain('8 letters and digits')
    expect(journal.called('readAuditJournal')).toHaveLength(1)
    await click(wrapper, 'Reset')
    expect(wrapper.find('#journal-reference-error').exists()).toBe(false)
    expect((wrapper.get('#journal-reference').element as HTMLInputElement).value).toBe('')
  })

  test('a person is found by the username too', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('searchUsers', [{ id: CAROL, role: 'USER', status: 'ACTIVE' }])
    journal.answer('readAuditJournal', page([entryWith()]))
    const wrapper = await start(journal)
    expect(wrapper.get('#journal-person').attributes('type')).toBe('text')
    await set(wrapper, 'person', '00123')
    await narrow(wrapper)
    expect(journal.called('searchUsers')[0]?.args[0]).toBe('00123')
    expect(journal.router.currentRoute.value.fullPath).toBe(`/admin/audit?person=${CAROL}`)
  })

  test('nobody with the email, or a search that fails, keeps the log as it is and says why', async () => {
    const journal = await adminAt('/admin/audit')
    journal.answer('searchUsers', [], refused(503))
    journal.answer('readAuditJournal', page([entryWith()]))
    const wrapper = await start(journal)
    await set(wrapper, 'person', 'nobody@acme.test')
    await narrow(wrapper)
    expect(wrapper.get('[data-testid="no-person"]').text()).toContain('nobody@acme.test')
    await narrow(wrapper)
    await vi.waitFor(() => expect(wrapper.find('[role="alert"]').exists()).toBe(true))
    expect(wrapper.find('[data-testid="no-person"]').exists()).toBe(false)
    expect(journal.router.currentRoute.value.query).toEqual({})
    expect(journal.called('readAuditJournal')).toHaveLength(1)
  })

  test('a target of the address stays while the fields narrow further, and its link shows every record', async () => {
    const journal = await adminAt(`/admin/audit?targetType=SERVICE_PROVIDER&targetId=${SP}`)
    journal.answer('readAuditJournal', page([entryWith()]), page([entryWith()]), page([entryWith()]))
    const wrapper = await start(journal)
    expect(wrapper.get('[data-testid="audit-filter"]').text()).toContain('Service Wiki')
    await set(wrapper, 'kind', 'SERVICES')
    await narrow(wrapper)
    expect(journal.called('readAuditJournal')[1]?.args).toEqual([{ ...EVERYTHING, target: { type: 'SERVICE_PROVIDER', id: SP }, kind: 'SERVICES' }])

    await wrapper.get('[data-testid="audit-filter"] a').trigger('click')
    await settle()
    expect(journal.router.currentRoute.value.query).toEqual({})
    expect(journal.called('readAuditJournal')[2]?.args).toEqual([EVERYTHING])
  })

  test('half of a target in the address is no target', async () => {
    const journal = await adminAt('/admin/audit?targetType=SERVICE_PROVIDER')
    journal.answer('readAuditJournal', page([]))
    const wrapper = await start(journal)
    expect(journal.called('readAuditJournal')[0]?.args).toEqual([EVERYTHING])
    expect(wrapper.find('[data-testid="audit-filter"]').exists()).toBe(false)
  })

  test('filters the server refuses are named', async () => {
    const journal = await adminAt('/admin/audit?person=not-an-id')
    journal.answer('readAuditJournal', refused(400))
    const wrapper = await start(journal)
    expect(wrapper.get('[data-testid="audit-refused"]').text()).toBe('Check the filters: there is no such period or target.')
  })
})
