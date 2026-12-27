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

    expect(['import-new', 'import-known', 'import-refused'].map((id) => text(wrapper, id))).toEqual(['2', '1', '1'])
    expect(text(wrapper, 'import-groups')).toBe('Sales, Staff and 1 more')
    expect(text(wrapper, 'import-over-limit')).toBe(en('import.overLimit', { count: 2 }))
    expect(wrapper.text()).toContain(en('import.firstIssues', { shown: '2', all: '7' }))
    const issues = wrapper.findAll('[data-testid="import-issue"]').map((it) => it.text())
    expect(issues[0]).toContain(en('import.problem.EMAIL'))
    expect(issues[1]).toContain('Board')

    await click(wrapper, en('import.start'))
    expect(document.body.textContent).toContain(en('import.startConsequence', { count: 2 }))
    await clickInBody(en('import.startConfirm'))
    expect(page.called('startUserImport')[0]?.args).toEqual([ID])
    expect(text(wrapper, 'import-progress')).toBe(en('import.progress', { done: '1', rows: '3' }))
    expect(wrapper.text()).toContain(en('import.created'))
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
