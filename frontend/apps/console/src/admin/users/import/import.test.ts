import type { Entitlements, UserImport, UserImportReport } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { adminAt, click, clickInBody, en, FREE, hasButton, HUB, refused, settle, submit, textsIn } from '../../../testing'
import { MAX_IMPORT_BYTES } from '../../admin'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  vi.useRealTimers()
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const ID = '3f1c9a52-6b0d-4e8a-9c47-1d2e5f8a7b36'

const reportWith = (overrides: Partial<UserImportReport> = {}): UserImportReport => ({
  rows: 3,
  done: 0,
  newUsers: 2,
  newWithoutEmail: 0,
  knownUsers: 1,
  refused: 0,
  overLimit: 0,
  newGroups: 0,
  groupNames: [],
  issueCount: 0,
  issues: [],
  ...overrides,
})

const importWith = (status: UserImport['status'], overrides: Partial<UserImport> = {}): UserImport => ({
  id: ID,
  status,
  reason: null,
  createdAt: '2026-12-01T10:00:00Z',
  report: status === 'CHECKING' || status === 'REFUSED' ? null : reportWith(),
  ...overrides,
})

async function open(imports: (UserImport | null)[], entitlements: Entitlements = HUB) {
  const page = await adminAt('/admin/users/import', entitlements)
  page.answer('getLatestUserImport', ...imports)
  mounted = await page.start()
  return { page, wrapper: mounted }
}

const text = (wrapper: VueWrapper, id: string) => wrapper.get(`[data-testid="${id}"]`).text()
const has = (wrapper: VueWrapper, id: string) => wrapper.find(`[data-testid="${id}"]`).exists()

async function pick(wrapper: VueWrapper, file: File) {
  const input = wrapper.get<HTMLInputElement>('input[type="file"]')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
}

const FILE = new File(['email\nada@acme.test\n'], 'users.csv', { type: 'text/csv' })

describe('an import of users', () => {
  test('is reached from the users, whose item of the navigation stays marked', async () => {
    const page = await adminAt('/admin/users')
    page.answer('getLatestUserImport', null)
    mounted = await page.start()
    await mounted.get('a[href="/console/admin/users/import"]').trigger('click')
    await settle()
    expect(mounted.get('h1').text()).toBe(en('import.title'))
    expect(mounted.get('[aria-current="page"]').text()).toBe(en('nav.users'))
    expect(has(mounted, 'import-status')).toBe(false)
  })

  test('uploads the file and shows that it is checked', async () => {
    const { page, wrapper } = await open([null, importWith('CHECKING')])
    page.answer('uploadUserImport', ID)
    await pick(wrapper, FILE)
    await submit(wrapper, 'users-form')
    expect(page.called('uploadUserImport')[0]?.args).toEqual([FILE])
    expect(text(wrapper, 'import-status')).toBe(en('import.status.CHECKING'))
    expect(has(wrapper, 'users-form')).toBe(false)
  })

  test('does not send a file over the limit, and explains what the server refuses', async () => {
    const { page, wrapper } = await open([null, null, importWith('READY')])
    page.answer('uploadUserImport', refused(422), refused(413), refused(409))
    await submit(wrapper, 'users-form')
    await pick(wrapper, new File([new Uint8Array(MAX_IMPORT_BYTES + 1)], 'big.csv'))
    await submit(wrapper, 'users-form')
    expect(page.called('uploadUserImport')).toHaveLength(0)
    expect(wrapper.text()).toContain(en('import.tooLarge'))

    await pick(wrapper, FILE)
    await submit(wrapper, 'users-form')
    expect(wrapper.text()).toContain(en('import.reason.EMPTY'))
    await submit(wrapper, 'users-form')
    expect(wrapper.text()).toContain(en('import.tooLarge'))
  })

  test('gives way to the one another admin uploaded first', async () => {
    const { page, wrapper } = await open([null, importWith('READY')])
    page.answer('uploadUserImport', refused(409))
    await pick(wrapper, FILE)
    await submit(wrapper, 'users-form')
    expect(text(wrapper, 'import-status')).toBe(en('import.status.READY'))
  })

  test('shows what the file would do, row by row where something is wrong, and starts once confirmed', async () => {
    const report = reportWith({
      newUsers: 4,
      refused: 1,
      overLimit: 2,
      newGroups: 3,
      groupNames: ['Sales', 'Staff'],
      issueCount: 7,
      issues: [
        { row: 4, problem: 'EMAIL', group: null },
        { row: 5, problem: 'MANAGED_GROUP', group: 'Board' },
      ],
    })
    const { page, wrapper } = await open([importWith('READY', { report }), importWith('APPLYING', { report: reportWith({ done: 1, newUsers: 1, knownUsers: 0 }) })])
    page.answer('startUserImport', undefined)

    expect(['import-new', 'import-known', 'import-refused'].map((id) => text(wrapper, id))).toEqual(['4', '1', '1'])
    expect(text(wrapper, 'import-groups')).toBe('Sales, Staff and 1 more')
    expect(text(wrapper, 'import-over-limit')).toBe(en('import.overLimit', { count: 2 }))
    expect(wrapper.text()).toContain(en('import.firstIssues', { shown: '2', all: '7' }))
    const issues = wrapper.findAll('[data-testid="import-issue"]').map((it) => it.text())
    expect(issues[0]).toContain(en('import.problem.EMAIL'))
    expect(issues[1]).toContain('Board')

    await click(wrapper, en('import.start'))
    expect(document.body.textContent).toContain(en('import.startConsequence', { count: 2 }))
    expect(document.body.textContent).toContain(en('import.startKnown'))
    expect(document.body.textContent).not.toContain('QR code on')
    await clickInBody(en('import.startConfirm'))
    expect(page.called('startUserImport')[0]?.args).toEqual([ID])
    expect(text(wrapper, 'import-progress')).toBe(en('import.progress', { done: '1', rows: '3' }))
    expect(wrapper.text()).toContain(en('import.created'))
  })

  test('promises a mail only to those with an email, and sends the admin to the QR codes of the others', async () => {
    const { page, wrapper } = await open([
      importWith('READY', { report: reportWith({ newUsers: 5, newWithoutEmail: 2, overLimit: 2 }) }),
      importWith('APPLYING', { report: reportWith({ done: 1, newUsers: 1, newWithoutEmail: 1 }) }),
    ])
    page.answer('startUserImport', undefined)
    expect(text(wrapper, 'import-without-email')).toBe(en('import.withoutEmail', { count: 2 }))

    await click(wrapper, en('import.start'))
    const question = document.querySelector('[role="alertdialog"]')?.textContent
    expect(question).toContain(en('import.startConsequence', { count: 1 }))
    expect(question).toContain(en('import.withoutEmail', { count: 2 }))
    await clickInBody(en('import.startConfirm'))
    expect(has(wrapper, 'import-without-email')).toBe(false)
  })

  test('mentions no mail when nobody new has an email', async () => {
    const { wrapper } = await open([importWith('READY', { report: reportWith({ newWithoutEmail: 2 }) })])
    await click(wrapper, en('import.start'))
    const question = document.querySelector('[role="alertdialog"]')?.textContent
    expect(question).not.toContain('by email')
    expect(question).toContain(en('import.withoutEmail', { count: 2 }))
  })

  test.each(['DONE', 'CANCELLED'] as const)('says after its end (%s) who got no mail, and nothing when everybody did', async (status) => {
    const { wrapper } = await open([importWith(status, { report: reportWith({ done: 3, newWithoutEmail: 1 }) })])
    expect(text(wrapper, 'import-without-email')).toBe(en('import.addedWithoutEmail', { count: 1 }))
    mounted?.unmount()
    const mailed = await open([importWith(status, { report: reportWith({ done: 3 }) })])
    expect(has(mailed.wrapper, 'import-without-email')).toBe(false)
  })

  test.each([
    ['an admin stopped it', null],
    ['nobody started it in time', 'EXPIRED'],
    ['the plan lost the feature', 'UNAVAILABLE'],
  ] as const)('says nothing of added users when it ended before its start because %s', async (_, reason) => {
    const page = await adminAt('/admin/users/import')
    page.answer('countAwaitingLink', 2)
    page.answer('getLatestUserImport', importWith('CANCELLED', { reason, report: reportWith({ done: 0, newUsers: 5, newWithoutEmail: 2, overLimit: 1 }) }))
    mounted = await page.start()
    expect(has(mounted, 'import-status')).toBe(true)
    for (const id of ['import-without-email', 'import-over-limit', 'import-counts', 'to-links']) expect(has(mounted, id)).toBe(false)
    expect(page.called('countAwaitingLink')).toEqual([])
  })

  test('leads to the QR codes once it has ended, while somebody waits for one', async () => {
    const links = async (status: UserImport['status'], waiting: number | Error, newWithoutEmail = 1) => {
      mounted?.unmount()
      const page = await adminAt('/admin/users/import')
      page.answer('countAwaitingLink', waiting)
      page.answer('getLatestUserImport', importWith(status, { report: reportWith({ done: 3, newWithoutEmail }) }))
      mounted = await page.start()
      return { page, to: mounted.findAll('[data-testid="to-links"]').map((it) => it.attributes('href')) }
    }
    expect((await links('DONE', 2)).to).toEqual(['/console/admin/users/links'])
    expect((await links('CANCELLED', 2)).to).toEqual(['/console/admin/users/links'])
    expect((await links('DONE', 0)).to).toEqual([])
    const ready = await links('READY', 2)
    expect(ready.to).toEqual([])
    expect(ready.page.called('countAwaitingLink')).toEqual([])
    expect((await links('DONE', refused(503))).to).toEqual([])
  })

  test.each(['DONE', 'CANCELLED'] as const)('that brought in nobody new without an email (%s) still tells who waits since an earlier one', async (status) => {
    const page = await adminAt('/admin/users/import')
    page.answer('countAwaitingLink', 2, 0)
    page.answer('getLatestUserImport', importWith(status, { report: reportWith({ done: 3, newUsers: 0, knownUsers: 3 }) }))
    mounted = await page.start()
    expect(text(mounted, 'import-without-email')).toContain(en('users.awaitLink', { count: 2 }))
    expect(mounted.get('[data-testid="to-links"]').attributes('href')).toBe('/console/admin/users/links')
    await page.queries.invalidateQueries()
    await settle()
    expect(has(mounted, 'import-without-email')).toBe(false)
  })

  test('shows a file with usernames, and warns of the zeros a spreadsheet drops', async () => {
    const { wrapper } = await open([null])
    const rows = wrapper.get('pre').text().split('\n')
    expect(rows[0]).toBe('email,username,name,groups')
    expect(rows).toContain(',00123,Grace Hopper,Factory')
    expect(wrapper.text()).toContain(en('import.ruleZeros'))
  })

  test('says of a bad username and of logins that do not fit what to do', async () => {
    const issues = (['USERNAME', 'LOGIN_CONFLICT', 'REPEATED'] as const).map((problem, at) => ({ row: at + 2, problem, group: null }))
    const { wrapper } = await open([importWith('READY', { report: reportWith({ refused: 3, issueCount: 3, issues }) })])
    const shown = wrapper.findAll('[data-testid="import-issue"]').map((it) => it.text())
    expect(shown).toHaveLength(3)
    issues.forEach(({ problem }, at) => expect(shown[at]).toContain(en(`import.problem.${problem}`)))
  })

  test('is read again while something happens, and no more once it is done', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const running = importWith('APPLYING', { report: reportWith({ done: 2 }) })
    const { page, wrapper } = await open([importWith('CHECKING'), running, importWith('DONE', { report: reportWith({ done: 3 }) })])
    const reads = () => page.called('getLatestUserImport').length
    vi.advanceTimersByTime(2_000)
    await settle()
    expect(text(wrapper, 'import-progress')).toContain('2')
    vi.advanceTimersByTime(4_000)
    await settle()
    expect(reads()).toBe(2)
    vi.advanceTimersByTime(1_000)
    await settle()
    expect(text(wrapper, 'import-status')).toBe(en('import.status.DONE'))
    vi.advanceTimersByTime(60_000)
    await settle()
    expect(reads()).toBe(3)
    expect(has(wrapper, 'users-form')).toBe(true)
  })

  test('is stopped by an admin, also when it moved on meanwhile', async () => {
    const { page, wrapper } = await open([importWith('APPLYING'), importWith('CANCELLED', { report: reportWith({ done: 2 }) })])
    page.answer('cancelUserImport', refused(409), undefined)
    await click(wrapper, en('import.cancel'))
    await clickInBody(en('import.cancelConfirm'))
    expect(document.body.textContent).toContain(en('import.movedOn'))
    await clickInBody(en('import.cancelConfirm'))
    expect(text(wrapper, 'import-status')).toBe(en('import.status.CANCELLED'))
    expect(has(wrapper, 'import-counts')).toBe(true)
  })

  test('says why the file was refused, and why an import ended by itself', async () => {
    const { wrapper } = await open([importWith('REFUSED', { reason: 'ENCODING' })])
    expect(text(wrapper, 'import-status')).toBe(en('import.reason.ENCODING'))
    expect(has(wrapper, 'users-form')).toBe(true)
    mounted?.unmount()
    const ended = await open([importWith('CANCELLED', { reason: 'EXPIRED' })])
    expect(text(ended.wrapper, 'import-status')).toBe(en('import.reason.EXPIRED'))
    expect(has(ended.wrapper, 'import-counts')).toBe(false)
  })

  test('cannot be started without the plan, and can still be seen and stopped', async () => {
    const { page, wrapper } = await open([importWith('READY')], FREE)
    page.answer('cancelUserImport', undefined)
    expect(has(wrapper, 'users-form')).toBe(false)
    await click(wrapper, en('import.cancel'))
    await clickInBody(en('import.cancelConfirm'))
    expect(page.called('cancelUserImport')).toHaveLength(1)
    expect(page.called('startUserImport')).toHaveLength(0)
    expect(hasButton(wrapper, en('import.check'))).toBe(false)
  })

  test('counts in the language of the page', () => {
    const ru = textsIn('ru')
    expect([1, 3, 5].map((count) => ru('import.overLimit', { count }).split(' ').slice(0, 2).join(' '))).toEqual(['1 новый', '3 новых', '5 новых'])
  })
})
