import { ApiError, type AccessLink, type ListedUser, type UserCard } from '@idp/api-client'
import { qrModules } from '@idp/ui'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import {
  adminAt,
  bodyButton,
  button,
  click,
  clickInBody,
  en,
  FREE,
  freshLoginTo,
  hasButton,
  HUB,
  inBody,
  PHONE,
  refused,
  settle,
  signOut,
  textsIn,
} from '../../../testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  vi.restoreAllMocks()
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const UNTIL = '2026-11-06T09:00:00Z'
const PAGE = '/admin/users/links'

const person = (id: string, name: string | null = null): ListedUser => ({ id, email: null, username: `n-${id}`, name, role: 'USER', status: 'INVITED' })
const linkOf = (id: string, name: string | null = null): AccessLink => ({ userId: id, username: `n-${id}`, name, token: `token-of-${id}`, expiresAt: UNTIL })
const listed = (...users: ListedUser[]) => ({ users, total: users.length })
const nobody = listed()
const TWO = listed(person('1', 'Ada Lovelace'), person('2'))
const TWO_LINKS = [linkOf('2'), linkOf('1', 'Ada Lovelace')]
const NEVER = new Promise(() => undefined)

/** An answer that comes only when the test gives it. */
function later<T>() {
  let give: (value: T) => void = () => undefined
  const answer = new Promise<T>((resolve) => (give = resolve))
  return { answer, give }
}

/** The admin comes back to the tab, or the network to the browser: either makes a list be read anew. */
async function comesBack() {
  window.dispatchEvent(new Event('visibilitychange'))
  await settle()
}
async function reconnects() {
  window.dispatchEvent(new Event('offline'))
  window.dispatchEvent(new Event('online'))
  await settle()
}

const leaves = () => {
  const event = new Event('beforeunload', { cancelable: true })
  window.dispatchEvent(event)
  return !event.defaultPrevented
}

type Page = Awaited<ReturnType<typeof adminAt>>

async function open(prepare: (page: Page) => void, path = PAGE, plan = HUB) {
  const page = await adminAt(path, plan)
  prepare(page)
  const wrapper = await page.start()
  mounted = wrapper
  return { page, wrapper }
}

/** The page with two sheets on it, and [lists] for what it reads from then on. */
async function withSheets(...lists: (ReturnType<typeof listed> | Error)[]) {
  const opened = await open((page) => {
    page.answer('listLinkUsers', TWO, ...(lists.length > 0 ? lists : [nobody]))
    page.answer('issueActivationLinks', TWO_LINKS)
  })
  await click(opened.wrapper, 'Make 2 QR codes')
  return opened
}

const rows = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="link-user"]').map((it) => it.get('a').text())
const sheets = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="access-sheet"]')
const question = () => document.querySelector<HTMLElement>('[role="alertdialog"]')
const issuedFor = (page: Page) => page.called('issueActivationLinks').map((it) => it.args[0])
const alert = (wrapper: VueWrapper) => wrapper.get('[role="alert"]')

describe('the page of who waits for a QR code', () => {
  test('makes the links of everybody it shows, and a sheet of each in the order of the list, on FREE too', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO, nobody)
      it.answer('issueActivationLinks', TWO_LINKS)
    }, PAGE, FREE)
    expect(page.called('listLinkUsers').map((it) => it.args)).toEqual([['MISSING', 0]])
    expect(rows(wrapper)).toEqual(['n-1', 'n-2'])
    expect(wrapper.find('[data-testid="links-first"]').exists()).toBe(false)

    await click(wrapper, 'Make 2 QR codes')
    expect(issuedFor(page)).toEqual([['1', '2']])
    const [ada, other] = sheets(wrapper)
    expect(ada?.get('h3').text()).toBe('Ada Lovelace')
    expect(ada?.get('[data-testid="sheet-username"]').text()).toBe('n-1')
    expect(ada?.get('[data-testid="sheet-address"]').text()).toBe('https://acme.idp.test')
    const until = new Intl.DateTimeFormat('en', { day: 'numeric', month: 'long', year: 'numeric', hour: 'numeric', minute: '2-digit', timeZoneName: 'short' })
    expect(ada?.get('[data-testid="sheet-until"]').text()).toBe(until.format(new Date(UNTIL)))
    expect(ada?.get('path').attributes('d')).toBe(qrModules('https://acme.idp.test/invite#token=token-of-1&login=n-1').path)
    expect(ada?.get('svg').attributes('aria-label')).toBe('QR code of the link for Ada Lovelace (n-1)')
    expect(ada?.text()).toContain(en('sheet.advice'))
    expect(other?.get('h3').text()).toBe('n-2')
    expect(other?.get('path').attributes('d')).toBe(qrModules('https://acme.idp.test/invite#token=token-of-2&login=n-2').path)
    expect(wrapper.find('[data-testid="link-user"]').exists()).toBe(false)
  })

  test('keeps the tokens in no cache, store, address or storage', async () => {
    const { page } = await withSheets()
    const kept = [
      page.queries.getQueryCache().getAll().map((it) => it.state.data),
      page.queries.getMutationCache().getAll().map((it) => it.state),
      page.pinia.state.value,
      page.router.currentRoute.value.fullPath,
      [...page.browser.stored],
      { ...window.localStorage },
      { ...window.sessionStorage },
    ]
    expect(JSON.stringify(kept)).not.toContain('token-of')
  })

  test('says so when nobody waits, and leads to those who lost their QR code', async () => {
    const { page, wrapper } = await open((it) => it.answer('listLinkUsers', nobody))
    expect(wrapper.get('[data-testid="no-link-users"]').text()).toBe('Nobody waits for a QR code')
    expect(wrapper.findAll('button').some((it) => it.text().startsWith('Make'))).toBe(false)
    const lost = wrapper.findAll('a').find((it) => it.text() === en('links.toHolding'))
    expect(lost?.attributes('href')).toBe(`/console${PAGE}?again`)
    expect(page.called('issueActivationLinks')).toEqual([])
  })

  test('shows a hundred at a time, and the next ones once the sheets of the first are printed', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', { ...TWO, total: 3 }, listed(person('3')))
      it.answer('issueActivationLinks', TWO_LINKS, [linkOf('3')])
    })
    expect(wrapper.get('[data-testid="links-first"]').text()).toContain('The first 2 of 3 are shown.')
    await click(wrapper, 'Make 2 QR codes')
    await click(wrapper, 'Print')
    await click(wrapper, 'All sheets are printed')
    expect(rows(wrapper)).toEqual(['n-3'])
    expect(wrapper.find('[data-testid="links-first"]').exists()).toBe(false)
    expect(document.activeElement).toBe(wrapper.get('h1').element)
    await click(wrapper, 'Make 1 QR code')
    expect(issuedFor(page)).toEqual([['1', '2'], ['3']])
    expect(page.called('listLinkUsers').every((it) => it.args[1] === 0)).toBe(true)
  })

  test('draws a hundred QR codes little by little, and prints them only together', async () => {
    const ids = Array.from({ length: 100 }, (_, i) => String(i))
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', listed(...ids.map((id) => person(id))), nobody)
      it.answer('issueActivationLinks', ids.map((id) => linkOf(id)))
    })
    await click(wrapper, 'Make 100 QR codes')
    expect(sheets(wrapper).length).toBeGreaterThan(0)
    expect(sheets(wrapper).length).toBeLessThan(100)
    expect(wrapper.get('[data-testid="links-drawing"]').text()).toContain('of 100')
    expect(button(wrapper, 'Print').attributes('disabled')).toBeDefined()
    window.dispatchEvent(new Event('beforeprint'))
    await settle()
    expect(wrapper.find('[data-testid="links-check"]').exists()).toBe(false)

    await vi.waitFor(() => expect(sheets(wrapper)).toHaveLength(100), 5_000)
    await settle()
    expect(wrapper.find('[data-testid="links-drawing"]').exists()).toBe(false)
    await click(wrapper, 'Print')
    expect(page.browser.prints).toBe(1)
  }, 20_000)

  test('is in the language of the page, the sheets too', async () => {
    const ja = textsIn('ja')
    const { page, wrapper } = await open((it) => {
      it.i18n.locale.value = 'ja'
      it.answer('listLinkUsers', TWO, nobody)
      it.answer('issueActivationLinks', TWO_LINKS)
    })
    await click(wrapper, ja('links.make', { count: 2 }))
    expect(sheets(wrapper)[0]?.text()).toContain(ja('sheet.scan'))
    expect(sheets(wrapper)[0]?.get('[data-testid="sheet-until"]').text()).toContain('2026年11月6日')
    page.i18n.locale.value = 'en'
    await settle()
    expect(sheets(wrapper)[0]?.text()).toContain(en('sheet.scan'))
  })
})

describe('the sheets', () => {
  test('stay until the admin says that all are printed, which no browser can tell', async () => {
    const { page, wrapper } = await withSheets()
    expect(document.activeElement?.getAttribute('aria-label')).toBe('2 QR codes are ready')
    expect(wrapper.text()).toContain(en('links.once'))
    expect(hasButton(wrapper, 'All sheets are printed')).toBe(false)

    await click(wrapper, 'Print')
    expect(page.browser.prints).toBe(1)
    expect(sheets(wrapper)).toHaveLength(2)
    expect(wrapper.get('[data-testid="links-check"]').text()).toBe(en('links.check'))
    expect(leaves()).toBe(false)
    await click(wrapper, 'Print again')
    expect(page.browser.prints).toBe(2)

    await click(wrapper, 'All sheets are printed')
    expect(sheets(wrapper)).toEqual([])
    expect(document.body.innerHTML).not.toContain('Ada Lovelace')
    expect(leaves()).toBe(true)
    await page.router.push('/admin/users')
    expect(page.router.currentRoute.value.name).toBe('users')
  })

  test('count a print from the menu of the browser too', async () => {
    const { wrapper } = await withSheets()
    window.dispatchEvent(new Event('beforeprint'))
    await settle()
    expect(hasButton(wrapper, 'All sheets are printed')).toBe(true)
  })

  test.each([
    ['before', false],
    ['after', true],
  ])('are not left without a question %s they were printed', async (_, printed) => {
    const { page, wrapper } = await withSheets()
    if (printed) await click(wrapper, 'Print')
    expect(leaves()).toBe(false)
    await page.router.push('/admin/users')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('links')
    expect(question()?.textContent).toContain(en('links.leaveConsequence'))
    await clickInBody('Cancel')
    expect(question()).toBeNull()
    expect(sheets(wrapper)).toHaveLength(2)

    await page.router.push(`${PAGE}?again`)
    await settle()
    expect(page.router.currentRoute.value.query).toEqual({})
    await clickInBody('Cancel')
    await page.router.push('/admin/groups')
    await settle()
    page.answer('listGroups', [])
    await clickInBody('Leave the page')
    expect(page.router.currentRoute.value.name).toBe('groups')
    expect(leaves()).toBe(true)
    expect(sheets(wrapper)).toEqual([])
  })

  test('start anew with each hundred', async () => {
    const { wrapper } = await open((it) => {
      it.answer('listLinkUsers', { ...TWO, total: 3 }, listed(person('3')))
      it.answer('issueActivationLinks', TWO_LINKS, [linkOf('3')])
    })
    await click(wrapper, 'Make 2 QR codes')
    await click(wrapper, 'Print')
    await click(wrapper, 'All sheets are printed')
    await click(wrapper, 'Make 1 QR code')
    expect(sheets(wrapper)).toHaveLength(1)
    expect(wrapper.find('[data-testid="links-check"]').exists()).toBe(false)
    expect(hasButton(wrapper, 'All sheets are printed')).toBe(false)
  })

  test('stay when the session ends, and the login is reached again once all are printed', async () => {
    const { page, wrapper } = await withSheets(nobody, refused(401))
    const asked: boolean[] = []
    page.browser.assign = () => void asked.push(!leaves())
    await comesBack()
    expect(asked).toEqual([true])
    expect(sheets(wrapper)).toHaveLength(2)

    await click(wrapper, 'Print')
    await click(wrapper, 'All sheets are printed')
    const now = Date.now()
    vi.spyOn(Date, 'now').mockImplementation(() => now + 60_000)
    await comesBack()
    expect(asked).toEqual([true, false])
  })

  test('are not offered for the same users again when the list cannot be read after them', async () => {
    const { wrapper } = await withSheets(refused(503))
    await click(wrapper, 'Print')
    await click(wrapper, 'All sheets are printed')
    expect(alert(wrapper).text()).toContain('Something went wrong')
    expect(rows(wrapper)).toEqual([])
    expect(wrapper.findAll('button').some((it) => it.text().startsWith('Make'))).toBe(false)
  })

  test('leave with the session when the admin signs out', async () => {
    const { page, wrapper } = await withSheets()
    page.answer('logout', undefined)
    await signOut()
    expect(page.router.currentRoute.value.name).toBe('signed-out')
    expect(question()).toBeNull()
    expect(leaves()).toBe(true)
    expect(wrapper.html()).not.toContain('n-1')
  })

  test('ask once and not twice when the page left for loads a new release', async () => {
    const { page } = await withSheets()
    const left: [string, boolean][] = []
    page.browser.assign = (url) => void left.push([url, leaves()])
    page.release.observe('2.0.0')
    await page.router.push('/admin/plan')
    await settle()
    expect(left).toEqual([])
    await clickInBody('Leave the page')
    expect(left).toEqual([['/console/admin/plan', true]])
  })
})

describe('the request for QR codes', () => {
  test('is sent once and holds the page, with a word on why', async () => {
    const { answer, give } = later<AccessLink[]>()
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO, nobody)
      it.answer('issueActivationLinks', answer)
    })
    expect(leaves()).toBe(true)
    await click(wrapper, 'Make 2 QR codes')
    expect(button(wrapper, 'Make 2 QR codes').attributes('disabled')).toBeDefined()
    button(wrapper, 'Make 2 QR codes').element.click()
    expect(wrapper.find('[data-testid="links-wait"]').exists()).toBe(false)

    const scrolled = vi.spyOn(HTMLElement.prototype, 'scrollIntoView')
    await page.router.push('/admin/users')
    expect(page.router.currentRoute.value.name).toBe('links')
    const wait = wrapper.get('[data-testid="links-wait"]')
    expect(wait.text()).toBe(en('links.wait'))
    expect(scrolled.mock.contexts).toEqual([wait.element])
    expect(leaves()).toBe(false)
    expect(question()).toBeNull()

    give([...TWO_LINKS])
    await settle()
    expect(issuedFor(page)).toHaveLength(1)
    expect(sheets(wrapper)).toHaveLength(2)
    expect(question()).toBeNull()
  })

  test('does not hold the page for good when no answer comes', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO)
      it.answer('issueActivationLinks', NEVER)
    })
    await click(wrapper, 'Make 2 QR codes')
    expect(leaves()).toBe(false)
    const now = Date.now()
    vi.spyOn(Date, 'now').mockImplementation(() => now + 10_000)
    expect(leaves()).toBe(true)
    await page.router.push('/admin/users')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('users')
  })

  test('lets the admin sign out, and shows nothing after it', async () => {
    const { answer, give } = later<AccessLink[]>()
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO)
      it.answer('issueActivationLinks', answer)
      it.answer('logout', undefined)
    })
    await click(wrapper, 'Make 2 QR codes')
    await signOut()
    expect(page.router.currentRoute.value.name).toBe('signed-out')
    expect(leaves()).toBe(true)
    give([...TWO_LINKS])
    await settle()
    expect(sheets(wrapper)).toEqual([])
    expect(leaves()).toBe(true)
  })

  test.each([
    ['set a password', 422],
    ['was erased', 404],
  ])('that fails because somebody %s reads the list anew, says so and leaves the next try to the admin', async (_, status) => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO, listed(person('2')), nobody)
      it.answer('issueActivationLinks', refused(status), [linkOf('2')])
    })
    await click(wrapper, 'Make 2 QR codes')
    expect(alert(wrapper).text()).toBe(en('links.refused'))
    expect(rows(wrapper)).toEqual(['n-2'])
    expect(issuedFor(page)).toHaveLength(1)
    expect(document.activeElement).toBe(button(wrapper, 'Make 1 QR code').element)
    expect(leaves()).toBe(true)

    await click(wrapper, 'Make 1 QR code')
    expect(issuedFor(page)[1]).toEqual(['2'])
    expect(sheets(wrapper)).toHaveLength(1)
  })

  test('needs a fresh login, which leads back to the page', async () => {
    const { wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO)
      it.answer('issueActivationLinks', refused(403, 'reauthentication_required'))
    })
    await click(wrapper, 'Make 2 QR codes')
    expect(alert(wrapper).text()).toContain(en('problem.reauthenticate'))
    expect(alert(wrapper).get('a').attributes('href')).toBe(freshLoginTo(PAGE))
  })

  test('tells how long to wait after too many', async () => {
    const { wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO)
      it.answer('issueActivationLinks', new ApiError(429, 1_200, null))
    })
    await click(wrapper, 'Make 2 QR codes')
    expect(alert(wrapper).text()).toBe('Too many attempts. Try again in 20 minutes.')
    expect(rows(wrapper)).toEqual(['n-1', 'n-2'])
  })

  test('that got no answer is made again for the same users, though the server may have made their links already', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO, TWO, TWO, nobody)
      it.answer('issueActivationLinks', new TypeError('Failed to fetch'), TWO_LINKS)
    })
    const reads = () => page.called('listLinkUsers').length
    await comesBack()
    expect(reads()).toBe(2)
    await reconnects()
    expect(reads()).toBe(3)

    await click(wrapper, 'Make 2 QR codes')
    await comesBack()
    await reconnects()
    expect(reads()).toBe(3)
    await click(wrapper, 'Make 2 QR codes')
    expect(issuedFor(page)).toEqual([['1', '2'], ['1', '2']])
    expect(sheets(wrapper)).toHaveLength(2)
  })

  test('goes to the login without a question when the session is over', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO)
      it.answer('issueActivationLinks', refused(401))
    })
    const asked: boolean[] = []
    page.browser.assign = () => void asked.push(!leaves())
    await click(wrapper, 'Make 2 QR codes')
    expect(asked).toEqual([false])
  })

  test('is not offered while the list cannot be read', async () => {
    const { wrapper } = await open((it) => it.answer('listLinkUsers', refused(503)))
    expect(alert(wrapper).text()).toContain('Something went wrong')
    expect(wrapper.findAll('button').some((it) => it.text().startsWith('Make'))).toBe(false)
  })
})

describe('a QR code that was lost', () => {
  const lost = (prepare: (page: Page) => void = () => undefined) =>
    open((page) => {
      page.answer('listLinkUsers', TWO)
      prepare(page)
    }, `${PAGE}?again`)

  async function select(wrapper: VueWrapper, username: string) {
    await wrapper.get(`input[aria-label="Select ${username}"]`).setValue(true)
  }

  test('is replaced only for whom the admin picks, after a question', async () => {
    const { page, wrapper } = await lost((it) => it.answer('issueActivationLinks', [linkOf('2')]))
    expect(page.called('listLinkUsers')[0]?.args).toEqual(['LIVE', 0])
    expect(button(wrapper, 'Make new QR codes').attributes('disabled')).toBeDefined()
    await select(wrapper, 'n-2')
    await click(wrapper, 'Make new QR codes')
    expect(question()?.textContent).toContain('Make a new QR code for 1 user?')
    expect(question()?.textContent).toContain(en('links.againConsequence'))
    await clickInBody('Cancel')
    expect(issuedFor(page)).toEqual([])

    await click(wrapper, 'Make new QR codes')
    await clickInBody('Make them')
    expect(issuedFor(page)).toEqual([['2']])
    expect(question()).toBeNull()
    expect(sheets(wrapper)).toHaveLength(1)
    expect(document.activeElement?.getAttribute('aria-label')).toBe('1 QR code is ready')
    await click(wrapper, 'Print')
    await click(wrapper, 'All sheets are printed')
    expect(wrapper.findAll<HTMLInputElement>('input[name="select"]').some((it) => it.element.checked)).toBe(false)
  })

  test('is replaced for everybody on the page at once', async () => {
    const { page, wrapper } = await lost((it) => it.answer('issueActivationLinks', TWO_LINKS))
    await wrapper.get('input[name="select-all"]').setValue(true)
    await click(wrapper, 'Make new QR codes')
    expect(question()?.textContent).toContain('Make new QR codes for 2 users?')
    await clickInBody('Make them')
    expect(issuedFor(page)).toEqual([['1', '2']])
  })

  test('that somebody used after all refuses the whole call, and only the others stay picked', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', TWO, listed(person('2')))
      it.answer('issueActivationLinks', refused(422), [linkOf('2')])
    }, `${PAGE}?again`)
    await wrapper.get('input[name="select-all"]').setValue(true)
    await click(wrapper, 'Make new QR codes')
    await clickInBody('Make them')
    expect(question()).toBeNull()
    expect(alert(wrapper).text()).toBe(en('links.refused'))
    await click(wrapper, 'Make new QR codes')
    await clickInBody('Make them')
    expect(issuedFor(page)).toEqual([['1', '2'], ['2']])
  })

  test('is asked for once from the question, and a fresh login leads back to the same list', async () => {
    const { answer, give } = later<Error>()
    const { page, wrapper } = await lost((it) => it.answer('issueActivationLinks', answer.then((error) => Promise.reject(error))))
    await select(wrapper, 'n-1')
    await click(wrapper, 'Make new QR codes')
    await clickInBody('Make them')
    expect(bodyButton('Make them')?.disabled).toBe(true)
    await clickInBody('Make them')
    expect(issuedFor(page)).toHaveLength(1)
    give(refused(403, 'reauthentication_required'))
    await settle()
    expect(inBody('[role="alert"]')).toHaveLength(1)
    expect(alert(wrapper).get('a').attributes('href')).toBe(freshLoginTo(`${PAGE}?again`))
  })

  test('is found page by page, and nobody stays picked unseen', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', { ...TWO, total: 150 }, { ...listed(person('3')), total: 101 }, nobody)
    }, `${PAGE}?again`)
    await select(wrapper, 'n-1')
    await click(wrapper, 'Next')
    expect(page.called('listLinkUsers')[1]?.args).toEqual(['LIVE', 100])
    expect(page.router.currentRoute.value.query).toEqual({ again: null, page: '2' })
    expect(rows(wrapper)).toEqual(['n-3'])
    expect(button(wrapper, 'Make new QR codes').attributes('disabled')).toBeDefined()
    await wrapper.findAll('a').find((it) => it.text() === en('links.toWaiting'))?.trigger('click')
    await settle()
    expect(page.called('listLinkUsers')[2]?.args).toEqual(['MISSING', 0])
    expect(wrapper.find('[data-testid="no-link-users"]').exists()).toBe(true)
  })

  test('is found on the page that the address names, to which a fresh login leads back', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', { ...TWO, total: 150 })
      it.answer('issueActivationLinks', refused(403, 'reauthentication_required'))
    }, `${PAGE}?again&page=2`)
    expect(page.called('listLinkUsers').map((it) => it.args)).toEqual([['LIVE', 100]])
    expect(wrapper.get('[data-testid="pager-range"]').text()).toBe('101–150 of 150')
    await select(wrapper, 'n-1')
    await click(wrapper, 'Make new QR codes')
    await clickInBody('Make them')
    expect(alert(wrapper).get('a').attributes('href')).toBe(freshLoginTo(`${PAGE}?again&page=2`))
  })

  test('is looked for from the top of the new page, and nobody of the page before can be picked meanwhile', async () => {
    const { answer, give } = later<ReturnType<typeof listed>>()
    const { wrapper } = await open((it) => it.answer('listLinkUsers', { ...TWO, total: 101 }, answer), `${PAGE}?again`)
    await click(wrapper, 'Next')
    const focused = document.activeElement
    expect(focused?.tagName).toBe('SECTION')
    expect(focused?.textContent).toContain(en('links.holding'))
    expect(wrapper.find('input[name="select"]').exists()).toBe(false)
    expect(hasButton(wrapper, 'Make new QR codes')).toBe(false)

    give({ ...listed(person('3')), total: 101 })
    await settle()
    expect(rows(wrapper)).toEqual(['n-3'])
    expect(document.activeElement).toBe(focused)
  })

  test('holds its page while the request for another runs and while the sheets are on the screen', async () => {
    const { answer, give } = later<AccessLink[]>()
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', { ...TWO, total: 102 })
      it.answer('issueActivationLinks', answer)
    }, `${PAGE}?again&page=2`)
    const pageShown = () => page.router.currentRoute.value.query.page
    await select(wrapper, 'n-2')
    await click(wrapper, 'Make new QR codes')
    await clickInBody('Make them')
    await page.router.push(`${PAGE}?again`)
    await settle()
    expect(pageShown()).toBe('2')
    expect(wrapper.find('[data-testid="links-wait"]').exists()).toBe(true)

    give([linkOf('2')])
    await settle()
    await page.router.push(`${PAGE}?again`)
    await settle()
    expect(pageShown()).toBe('2')
    expect(sheets(wrapper)).toHaveLength(1)
    expect(question()?.textContent).toContain(en('links.leaveConsequence'))
    await clickInBody('Leave the page')
    expect(pageShown()).toBeUndefined()
    expect(sheets(wrapper)).toEqual([])
  })

  test('asks nothing when its page becomes empty behind the sheets, and leads to the last page after them', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', { ...listed(person('3')), total: 101 }, { users: [], total: 100 }, { ...TWO, total: 100 })
      it.answer('issueActivationLinks', [linkOf('3')])
    }, `${PAGE}?again&page=2`)
    await select(wrapper, 'n-3')
    await click(wrapper, 'Make new QR codes')
    await clickInBody('Make them')
    expect(page.called('listLinkUsers')).toHaveLength(2)
    expect(question()).toBeNull()
    expect(sheets(wrapper)).toHaveLength(1)

    await click(wrapper, 'Print')
    await click(wrapper, 'All sheets are printed')
    expect(page.router.currentRoute.value.query).toEqual({ again: null })
    expect(rows(wrapper)).toEqual(['n-1', 'n-2'])
    expect(question()).toBeNull()
  })

  test('leads to the last page there is once the others used theirs', async () => {
    const { page, wrapper } = await open((it) => {
      it.answer('listLinkUsers', { ...TWO, total: 150 }, { users: [], total: 100 }, TWO)
    }, `${PAGE}?again`)
    await click(wrapper, 'Next')
    expect(page.called('listLinkUsers').map((it) => it.args[1])).toEqual([0, 100, 0])
    expect(page.router.currentRoute.value.query).toEqual({ again: null })
    expect(rows(wrapper)).toEqual(['n-1', 'n-2'])
  })
})

describe('the way to the page', () => {
  const toLinks = (wrapper: VueWrapper) => wrapper.find('[data-testid="to-links"]')

  test('stands above the users while somebody waits, on FREE too', async () => {
    const { wrapper } = await open((it) => it.answer('countAwaitingLink', 3), '/admin/users', FREE)
    expect(wrapper.get('[data-testid="awaiting-link"]').text()).toContain('3 users without an email wait for a QR code to sign in.')
    expect(toLinks(wrapper).attributes('href')).toBe(`/console${PAGE}`)
  })

  test.each([
    ['nobody waits', 0],
    ['nobody can tell', refused(503)],
  ])('is not there when %s', async (_, answer) => {
    const { wrapper } = await open((it) => it.answer('countAwaitingLink', answer), '/admin/users')
    expect(wrapper.find('[data-testid="user-count"]').exists()).toBe(true)
    expect(toLinks(wrapper).exists()).toBe(false)
  })

  test('is on the card of a user whose QR code still works, for when more were lost', async () => {
    const card = (linkUntil: string | null): UserCard => ({ ...person('1'), emailAdded: false, linkUntil, serviceProviders: [], groups: [], directory: null, events: [] })
    const prepare = (linkUntil: string | null) => (it: Page) => {
      it.answer('getUser', card(linkUntil))
      it.answer('listServiceProviders', [])
      it.answer('listGroups', [])
    }
    const links = (wrapper: VueWrapper) => wrapper.findAll('#access-link a').map((it) => it.attributes('href'))
    const { wrapper } = await open(prepare(UNTIL), '/admin/users/1')
    expect(links(wrapper)).toEqual([`/console${PAGE}?again`])
    wrapper.unmount()
    expect(links((await open(prepare(null), '/admin/users/1')).wrapper)).toEqual([])
  })

  test('leads to a page that a phone shows as cards', async () => {
    const { page, wrapper } = await open((it) => {
      it.resize(PHONE)
      it.answer('listLinkUsers', TWO)
    })
    expect(wrapper.find('table').exists()).toBe(false)
    expect(rows(wrapper)).toEqual(['n-1', 'n-2'])
    expect(page.browser.prints).toBe(0)
  })
})
