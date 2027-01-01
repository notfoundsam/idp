import { ApiError, type AccessLink, type UserCard } from '@idp/api-client'
import { qrModules } from '@idp/ui'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'
import {
  adminAt,
  bodyButton,
  bodyGet,
  button,
  click,
  clickInBody,
  en,
  FREE,
  freshLoginTo,
  hasButton,
  inBody,
  refused,
  settle,
  signOut,
  textsIn,
} from '../../testing'

let mounted: VueWrapper | null = null
const writeText = vi.fn<(text: string) => Promise<void>>()

beforeEach(() => {
  writeText.mockResolvedValue(undefined)
  vi.spyOn(window.navigator.clipboard, 'writeText').mockImplementation(writeText)
})

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  vi.restoreAllMocks()
  writeText.mockReset()
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const ID = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'
const TOKEN = 'k3Jq-Zr8_vXw2LmT5nB7cD9fG1hK4pS6tU8yA0eR2iO'
const UNTIL = '2026-11-06T09:00:00Z'
const INVITE_LINK = `https://acme.idp.test/invite#token=${TOKEN}&login=00123`
const LOGIN = `/login/?return=${encodeURIComponent(`/console/admin/users/${ID}`)}`
const RESET_LINK = `https://acme.idp.test/reset-password#token=${TOKEN}&login=00123`

const cardWith = (overrides: Partial<UserCard> = {}): UserCard => ({
  id: ID,
  email: null,
  username: '00123',
  emailAdded: false,
  linkUntil: null,
  name: null,
  role: 'USER',
  status: 'INVITED',
  serviceProviders: [],
  groups: [],
  directory: null,
  events: [],
  ...overrides,
})

const linkWith = (overrides: Partial<AccessLink> = {}): AccessLink => ({
  userId: ID,
  username: '00123',
  name: null,
  token: TOKEN,
  expiresAt: UNTIL,
  ...overrides,
})

const OTHER = '9b1f6c34-2a7d-4e58-8f03-6d4c5e7a8b90'

/** An answer that comes only when the test gives it. */
function later<T>() {
  let give: (value: T) => void = () => undefined
  const answer = new Promise<T>((resolve) => (give = resolve))
  return { answer, give }
}

const leaves = () => {
  const event = new Event('beforeunload', { cancelable: true })
  window.dispatchEvent(event)
  return !event.defaultPrevented
}

const cardPage = () => adminAt(`/admin/users/${ID}`)

async function start(page: Awaited<ReturnType<typeof adminAt>>) {
  mounted = await page.start()
  return mounted
}

const dialog = () => document.querySelector<HTMLElement>('[role="dialog"]')
const question = () => document.querySelector<HTMLElement>('[role="alertdialog"]')
const drawn = () => bodyGet('[role="dialog"] [data-testid="qr-code"] path').attributes('d')
const focused = (wrapper: VueWrapper, name: string) =>
  vi.waitFor(() => {
    if (document.activeElement !== button(wrapper, name).element) throw new Error(`The focus is on ${document.activeElement?.outerHTML.slice(0, 200)}`)
  })

async function createUser(wrapper: VueWrapper) {
  await click(wrapper, 'Invite a user')
  await bodyGet('#invite-username').setValue('00123')
  await bodyGet('[data-testid="invite-form"]').trigger('submit')
  await settle()
}

describe('the QR code of a new user without an email', () => {
  test('opens on their card once they are created, holds the link of the invitation and says until when it works', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ name: 'Dan Doe' }), cardWith({ name: 'Dan Doe', linkUntil: UNTIL }))
    page.answer('issueActivationLinks', [linkWith({ name: 'Dan Doe' })])
    const wrapper = await start(page)
    await createUser(wrapper)

    expect(page.called('issueActivationLinks').map((it) => it.args)).toEqual([[[ID]]])
    expect(dialog()?.textContent).toContain('QR code for Dan Doe (00123)')
    expect(drawn()).toBe(qrModules(INVITE_LINK).path)
    expect(bodyGet('[data-testid="qr-code"]').attributes('aria-label')).toBe('QR code of the link for Dan Doe (00123)')
    expect(bodyGet('[data-testid="link-expires"]').text()).toContain('Nov 6, 2026')
    expect(bodyGet('[data-testid="link-expires"]').text()).toContain('in person')
    expect(wrapper.get('[data-testid="link-until"]').text()).toContain('Nov 6, 2026')
    expect(dialog()?.contains(document.activeElement)).toBe(true)

    await clickInBody('Done')
    expect(dialog()).toBeNull()
    await focused(wrapper, 'Make a new QR code')
    expect(wrapper.get('[data-testid="admin-notice"]').text()).toBe(en('notice.added', { name: '00123' }))
  })

  test('is not made for a new user with an email', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ email: 'dan@acme.test' }))
    const wrapper = await start(page)
    await click(wrapper, 'Invite a user')
    await bodyGet('#invite-email').setValue('dan@acme.test')
    await bodyGet('#invite-username').setValue('00123')
    await bodyGet('[data-testid="invite-form"]').trigger('submit')
    await settle()

    expect(wrapper.get('[data-testid="user-login"]').text()).toBe('dan@acme.test')
    expect(page.called('issueActivationLinks')).toEqual([])
    expect(dialog()).toBeNull()
  })

  test.each([
    ['an old login', refused(403, 'reauthentication_required'), en('problem.reauthenticate')],
    ['a limit', new ApiError(429, 30, null), 'Try again in 30 seconds'],
    ['a network that is down', new TypeError('Failed to fetch'), 'The server could not be reached'],
  ])('that fails for %s leaves the user created, and the card says so and makes it later', async (_, failure, told) => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', failure, [linkWith()])
    const wrapper = await start(page)
    await createUser(wrapper)

    expect(dialog()).toBeNull()
    expect(wrapper.get('[data-testid="user-login"]').text()).toBe('00123')
    expect(wrapper.get('[data-testid="admin-notice"]').text()).toBe(en('notice.added', { name: '00123' }))
    expect(wrapper.get('#access-link [role="alert"]').text()).toContain(told)
    await focused(wrapper, 'Make a QR code')

    await click(wrapper, 'Make a QR code')
    expect(drawn()).toBe(qrModules(INVITE_LINK).path)
    expect(wrapper.find('#access-link [role="alert"]').exists()).toBe(false)
    expect(page.called('inviteUser')).toHaveLength(1)
  })

  test('opens once, and not when the card is opened again', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', [linkWith()])
    const wrapper = await start(page)
    await createUser(wrapper)
    await clickInBody('Done')

    await page.router.push('/admin/users')
    await settle()
    await page.router.push(`/admin/users/${ID}`)
    await settle()
    expect(page.called('issueActivationLinks')).toHaveLength(1)
    expect(dialog()).toBeNull()
  })
})

describe('a card that could not be read right after the creation', () => {
  test('makes no QR code when it is opened later, which might end one that somebody else handed out', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', refused(503), cardWith())
    const wrapper = await start(page)
    await createUser(wrapper)
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)

    await page.router.push('/admin/users')
    await settle()
    await page.router.push(`/admin/users/${ID}`)
    await settle()
    expect(hasButton(wrapper, 'Make a QR code')).toBe(true)
    expect(page.called('issueActivationLinks')).toEqual([])
  })

  test.each([
    ['has a QR code from another admin', cardWith({ linkUntil: UNTIL })],
    ['set a password already', cardWith({ status: 'ACTIVE' })],
  ])('makes none for a user who %s by the time it is read', async (_, card) => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', card)
    const wrapper = await start(page)
    await createUser(wrapper)
    expect(wrapper.find('#access-link').exists()).toBe(true)
    expect(page.called('issueActivationLinks')).toEqual([])
    expect(page.called('issueResetLink')).toEqual([])
  })
})

describe('the QR code on the card', () => {
  test('of an active user leads to a new password, on FREE too', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE)
    page.answer('getUser', cardWith({ status: 'ACTIVE' }))
    page.answer('issueResetLink', linkWith())
    const wrapper = await start(page)

    await click(wrapper, 'New password by QR code')
    expect(page.called('issueResetLink').map((it) => it.args)).toEqual([[ID]])
    expect(question()).toBeNull()
    expect(drawn()).toBe(qrModules(RESET_LINK).path)
    expect(dialog()?.textContent).toContain(en('link.scanReset'))
    expect(bodyGet('[data-testid="link-expires"]').text()).toContain('sets the new password')
    await clickInBody('Done')
    await focused(wrapper, 'New password by QR code')
  })

  test.each([
    ['a user with an email', { email: 'dan@acme.test' }],
    ['an active user with an email', { email: 'dan@acme.test', status: 'ACTIVE' as const }],
    ['a blocked user', { status: 'BLOCKED' as const }],
  ])('is not offered for %s', async (_, card) => {
    const page = await cardPage()
    page.answer('getUser', cardWith(card))
    const wrapper = await start(page)
    expect(wrapper.find('#access-link').exists()).toBe(false)
  })

  test.each([
    ['INVITED', 'Make a new QR code', 'issueActivationLinks', INVITE_LINK, [linkWith()]],
    ['ACTIVE', 'New password by QR code', 'issueResetLink', RESET_LINK, linkWith()],
  ] as const)('asks first when a link of a user %s would stop working', async (status, name, operation, link, answer) => {
    const page = await cardPage()
    page.answer('getUser', cardWith({ status, linkUntil: UNTIL }))
    page.answer(operation, answer)
    const wrapper = await start(page)

    await click(wrapper, name)
    expect(question()?.textContent).toContain(en('link.againConsequence'))
    await clickInBody('Cancel')
    expect(page.called(operation)).toEqual([])
    await focused(wrapper, name)

    await click(wrapper, name)
    await clickInBody('Make a new one')
    expect(page.called(operation)).toHaveLength(1)
    expect(question()).toBeNull()
    expect(drawn()).toBe(qrModules(link).path)
    expect(dialog()?.contains(document.activeElement)).toBe(true)
    await clickInBody('Done')
    await focused(wrapper, name)
  })

  test('is asked for once, however often the button is pressed', async () => {
    const { answer, give } = later<AccessLink[]>()
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', answer)
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    expect(button(wrapper, 'Make a QR code').attributes('disabled')).toBeDefined()
    button(wrapper, 'Make a QR code').element.click()
    give([linkWith()])
    await settle()
    expect(page.called('issueActivationLinks')).toHaveLength(1)
    expect(drawn()).toBe(qrModules(INVITE_LINK).path)
  })

  test('is asked for once from the question too', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith({ linkUntil: UNTIL }))
    page.answer('issueActivationLinks', new Promise(() => undefined))
    const wrapper = await start(page)
    await click(wrapper, 'Make a new QR code')
    await clickInBody('Make a new one')
    await clickInBody('Make a new one')
    expect(bodyButton('Make a new one')?.disabled).toBe(true)
    expect(page.called('issueActivationLinks')).toHaveLength(1)
  })

  test('holds the page from the request on, as the link before ends with it', async () => {
    const { answer, give } = later<AccessLink[]>()
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', answer)
    const wrapper = await start(page)
    expect(leaves()).toBe(true)
    await click(wrapper, 'Make a QR code')
    await page.router.push('/admin/users')
    expect(page.router.currentRoute.value.name).toBe('user')
    expect(leaves()).toBe(false)

    give([linkWith()])
    await settle()
    expect(drawn()).toBe(qrModules(INVITE_LINK).path)
    expect(inBody('[data-testid="link-held"]')).toHaveLength(1)
  })

  test('tells why the page stays while it is made', async () => {
    const { answer, give } = later<AccessLink[]>()
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', answer)
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    expect(wrapper.find('[data-testid="link-wait"]').exists()).toBe(false)

    const scrolled = vi.spyOn(HTMLElement.prototype, 'scrollIntoView')
    await page.router.push('/admin/users')
    const wait = wrapper.get('[data-testid="link-wait"]')
    expect(wait.text()).toBe(en('link.wait'))
    expect(scrolled.mock.contexts).toEqual([wait.element])
    give([linkWith()])
    await settle()
    expect(wrapper.find('[data-testid="link-wait"]').exists()).toBe(false)
  })

  test('does not hold the page for good when no answer comes', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', new Promise(() => undefined))
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    expect(leaves()).toBe(false)

    const now = Date.now()
    vi.spyOn(Date, 'now').mockImplementation(() => now + 10_000)
    expect(leaves()).toBe(true)
    await page.router.push('/admin/users')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('users')
  })

  test.each([
    ['confirmed', undefined, 'signed-out'],
    ['failed', new TypeError('Failed to fetch'), 'signed-out-unconfirmed'],
  ])('lets the admin sign out while it is made, also when the logout %s, and never opens after it', async (_, logout, shown) => {
    const { answer, give } = later<AccessLink[]>()
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', answer)
    page.answer('logout', logout)
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    await signOut()
    expect(page.router.currentRoute.value.name).toBe('signed-out')
    expect(wrapper.find(`[data-testid="${shown}"]`).exists()).toBe(true)
    expect(leaves()).toBe(true)

    give([linkWith()])
    await settle()
    expect(dialog()).toBeNull()
    expect(document.body.innerHTML).not.toContain('00123')
  })

  test('goes with the page when it opened before the server confirmed the logout', async () => {
    const { answer, give } = later<undefined>()
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', new Promise((resolve) => setTimeout(() => resolve([linkWith()]), 200)))
    page.answer('logout', answer)
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    await signOut()
    await vi.waitFor(() => expect(dialog()).not.toBeNull())
    give(undefined)
    await settle()
    expect(wrapper.find('[data-testid="signed-out"]').exists()).toBe(true)
    expect(dialog()).toBeNull()
  })

  test('asks nothing when the logout loads a new release', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', new Promise(() => undefined))
    page.answer('logout', undefined)
    const left: [string, boolean][] = []
    page.browser.assign = (url) => void left.push([url, leaves()])
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    page.release.observe('2.0.0')
    await signOut()
    expect(left).toEqual([['/console/signed-out', true]])
  })

  test('does not hold the card of a user whom the admin erased meanwhile', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', new Promise(() => undefined))
    page.answer('eraseUser', undefined)
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    await click(wrapper, 'Erase user')
    await clickInBody('Erase for good')
    expect(page.router.currentRoute.value.name).toBe('users')
    expect(wrapper.get('[data-testid="admin-notice"]').text()).toContain('00123')
  })

  test('lets the page go when it was refused', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', refused(503))
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    expect(leaves()).toBe(true)
    await page.router.push('/admin/users')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('users')
  })

  test('leads to the login without a question when the session is over', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', refused(401))
    const asked: boolean[] = []
    page.browser.assign = () => void asked.push(!leaves())
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    expect(asked).toEqual([false])
  })

  test('is not made once the user got an email while the question was open, and the focus stays on the page', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith({ linkUntil: UNTIL }), cardWith({ email: 'dan@acme.test' }))
    const wrapper = await start(page)
    await click(wrapper, 'Make a new QR code')
    expect(question()).not.toBeNull()
    await page.queries.invalidateQueries()
    await settle()
    expect(question()).toBeNull()
    expect(document.activeElement).toBe(wrapper.get('h1').element)
  })

  test('says why it was refused after the user spent the link while the question was open', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith({ status: 'ACTIVE', linkUntil: UNTIL }), cardWith({ status: 'ACTIVE' }))
    page.answer('issueResetLink', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'New password by QR code')
    expect(question()).not.toBeNull()
    await page.queries.invalidateQueries()
    await settle()
    expect(question()).toBeNull()
    await focused(wrapper, 'New password by QR code')

    await click(wrapper, 'New password by QR code')
    expect(wrapper.get('#access-link [role="alert"]').text()).toBe(en('refused.link'))
  })

  test('needs a fresh login, which leads back to the section, from the question too', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith({ linkUntil: UNTIL }))
    page.answer('issueActivationLinks', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, 'Make a new QR code')
    await clickInBody('Make a new one')

    const again = freshLoginTo(`/admin/users/${ID}#access-link`)
    expect(question()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(again)
    expect(inBody('[role="alert"]')).toHaveLength(1)
    await clickInBody('Cancel')
    expect(wrapper.get('#access-link [role="alert"] a').attributes('href')).toBe(again)
    expect(dialog()).toBeNull()
  })

  test('is refused for a user who got an email or another status meanwhile, with the reason', async () => {
    const page = await cardPage()
    page.answer('getUser', cardWith({ status: 'ACTIVE' }))
    page.answer('issueResetLink', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'New password by QR code')
    expect(wrapper.get('#access-link [role="alert"]').text()).toBe(en('refused.link'))
    expect(dialog()).toBeNull()
  })

  test('is shown in the language of the page', async () => {
    const ja = textsIn('ja')
    const page = await cardPage()
    page.i18n.locale.value = 'ja'
    page.answer('getUser', cardWith())
    page.answer('issueActivationLinks', [linkWith()])
    const wrapper = await start(page)
    await click(wrapper, ja('link.make'))
    expect(dialog()?.textContent).toContain(ja('link.title', { user: '00123' }))
    expect(hasButton(wrapper, 'Make a QR code')).toBe(false)
  })
})

describe('the open QR code', () => {
  async function open(...later: UserCard[]) {
    const page = await cardPage()
    page.answer('getUser', cardWith(), ...later)
    page.answer('issueActivationLinks', [linkWith()])
    const wrapper = await start(page)
    await click(wrapper, 'Make a QR code')
    expect(dialog()).not.toBeNull()
    return { page, wrapper }
  }

  test('stays on Escape and on a press beside it, and has no other button to close it than its own', async () => {
    await open()
    document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
    document.querySelector('.overlay')?.dispatchEvent(new Event('pointerdown', { bubbles: true }))
    await settle()
    expect(inBody('[role="dialog"] button').map((it) => it.textContent?.trim())).toEqual(['Copy the link', 'Done'])
  })

  test('holds back a navigation and says why, until it is closed', async () => {
    const { page } = await open()
    expect(inBody('[data-testid="link-held"]')).toEqual([])
    await page.router.push('/admin/users')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('user')
    expect(bodyGet('[data-testid="link-held"]').text()).toBe(en('link.once'))
    await page.router.push(`/admin/users/${OTHER}`)
    await settle()
    expect(page.router.currentRoute.value.params.id).toBe(ID)

    await clickInBody('Done')
    await page.router.push('/admin/users')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('users')
  })

  test('has the browser ask before the page goes away, and no longer once it is closed', async () => {
    await open()
    expect(leaves()).toBe(false)
    await clickInBody('Done')
    expect(leaves()).toBe(true)
  })

  test('does not keep the admin from the login for good when they stayed with it after the session ended', async () => {
    const { page } = await open()
    page.answer('getUser', refused(401))
    const read = async () => {
      await page.queries.invalidateQueries()
      await settle()
    }
    await read()
    await read()
    expect(page.browser.assigned).toEqual([LOGIN])
    await clickInBody('Done')

    const now = Date.now()
    vi.spyOn(Date, 'now').mockImplementation(() => now + 60_000)
    await read()
    expect(page.browser.assigned).toEqual([LOGIN, LOGIN])
  })

  test.each([
    ['confirms an email', { status: 'ACTIVE' as const, email: 'dan@acme.test' }],
    ['is blocked', { status: 'BLOCKED' as const }],
  ])('stays when the user %s meanwhile, and gives the focus to the page once closed', async (_, card) => {
    const { page, wrapper } = await open(cardWith(card))
    await page.queries.invalidateQueries()
    await settle()
    expect(wrapper.find('#access-link').exists()).toBe(false)
    expect(drawn()).toBe(qrModules(INVITE_LINK).path)
    await clickInBody('Done')
    expect(document.activeElement).toBe(wrapper.get('h1').element)
  })

  test('stays when the user activates the account in front of the admin', async () => {
    const { page, wrapper } = await open(cardWith({ status: 'ACTIVE' }))
    await page.queries.invalidateQueries()
    await settle()
    expect(hasButton(wrapper, 'New password by QR code')).toBe(true)
    expect(drawn()).toBe(qrModules(INVITE_LINK).path)
  })

  test('leaves its token in no cache, address, storage or store, and nowhere on the page once closed', async () => {
    const { page } = await open()
    const kept = () =>
      JSON.stringify([
        page.queries.getQueryCache().getAll().map((it) => [it.queryKey, it.state]),
        page.queries.getMutationCache().getAll().map((it) => it.state),
        page.pinia.state.value,
        page.router.currentRoute.value.fullPath,
        window.location.href,
        window.history.state,
        [...page.browser.stored],
        { ...window.localStorage },
        { ...window.sessionStorage },
        document.cookie,
      ])
    expect(page.queries.getMutationCache().getAll()).toHaveLength(1)
    expect(kept()).toContain(ID)
    expect(kept()).not.toContain(TOKEN)

    writeText.mockRejectedValue(new DOMException('denied', 'NotAllowedError'))
    await clickInBody('Copy the link')
    expect(document.body.innerHTML).toContain(TOKEN)
    await clickInBody('Done')
    expect(document.body.innerHTML).not.toContain(TOKEN)
    expect(kept()).not.toContain(TOKEN)
  })

  test('copies the link within the press, as Safari asks', async () => {
    await open()
    bodyButton('Copy the link')?.click()
    expect(writeText.mock.calls).toEqual([[INVITE_LINK]])
    await settle()
    expect(bodyGet('[role="dialog"] .access-link__result').text()).toBe('Copied.')
    expect(inBody('[data-testid="link-address"]')).toEqual([])
  })

  test('shows the link to copy by hand when the browser refuses', async () => {
    writeText.mockRejectedValue(new DOMException('denied', 'NotAllowedError'))
    await open()
    await clickInBody('Copy the link')
    expect(dialog()?.textContent).toContain(en('link.notCopied'))
    expect(bodyGet('[data-testid="link-address"]').text()).toBe(INVITE_LINK)
  })
})
