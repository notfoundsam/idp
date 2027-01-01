import type { Entitlements, ServiceProvider, UserCard, VersionedPolicy } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { consoleEn } from '../i18n'
import {
  adminAt,
  bodyGet,
  button,
  click,
  clickInBody,
  consoleAt,
  en,
  factorsWith,
  FREE,
  freshLoginTo,
  HUB,
  inBody,
  refused,
  SCRIPT_URL,
  sessionsOf,
  settle,
  signOut,
  submit,
  textsIn,
} from '../testing'
import { isFull } from './admin'
import { ENTITLEMENTS, salesLinkOf, SHOWN_FEATURES } from './entitlements'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const explanation = () => document.querySelector('[data-testid="hub-explanation"]')
const paragraphs = () => [...(explanation()?.querySelectorAll('p') ?? [])].map((it) => it.textContent)

async function closeExplanation() {
  inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
  await settle()
}

async function start(page: Awaited<ReturnType<typeof adminAt>>) {
  mounted = await page.start()
  return mounted
}

const ID = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'
const SP = '0b9f7e3c-5a1d-4c2e-8f6b-2d4a9c1e7b30'

const cardWith = (overrides: Partial<UserCard> = {}): UserCard => ({
  id: ID,
  email: 'carol@acme.test',
  username: null,
  emailAdded: false,
  linkUntil: null,
  name: null,
  role: 'USER',
  status: 'ACTIVE',
  serviceProviders: [],
  groups: [],
  directory: null,
  events: [],
  ...overrides,
})

const policyOf = (version: string, overrides: Partial<VersionedPolicy['policy']> = {}): VersionedPolicy => ({
  policy: { mfaForUsers: false, passkeyRequired: false, sessionIdleSeconds: 600, sessionAbsoluteSeconds: 3600, ...overrides },
  version,
})

const provider: ServiceProvider = {
  id: SP,
  entityId: 'https://wiki.example/saml',
  name: 'Wiki',
  acs: [{ index: 0, url: 'https://wiki.example/saml/acs', isDefault: true }],
  authnRequestsSigned: false,
  signingCertificates: [],
  settings: { nameIdFormat: 'EMAIL', signedPart: 'ASSERTION', signatureAlgorithm: 'RSA_PSS_SHA256', attributes: ['EMAIL'] },
  product: false,
  enabled: true,
}

const banners = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="hub-banner"]')
const has = (wrapper: VueWrapper, selector: string) => wrapper.find(selector).exists()
const hasText = (wrapper: VueWrapper, text: string) => wrapper.findAll('button').some((it) => it.text() === text)

/** What the header offers in place of the invitation: the dialog, the Hub explanation, the limit explanation, or nothing. */
function invitation(wrapper: VueWrapper): 'dialog' | 'hub' | 'limit' | 'none' {
  const action = wrapper.get('.page-header').findAll('button').find((it) => it.text().startsWith('Invite a user'))
  if (action === undefined) return 'none'
  if (action.attributes('data-testid') !== 'hub-action') return 'dialog'
  return action.find('[data-testid="hub-badge"]').exists() ? 'hub' : 'limit'
}

async function invite(wrapper: VueWrapper, email = 'carol@acme.test') {
  await click(wrapper, 'Invite a user')
  await bodyGet('#invite-email').setValue(email)
  await bodyGet('[data-testid="invite-form"]').trigger('submit')
  await settle()
}

const unblocking = (wrapper: VueWrapper) => (button(wrapper, 'Unblock').attributes('data-testid') === 'hub-action' ? 'limit' : 'unblock')

describe('the admin pages', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  test('read the entitlements once across pages while they are fresh', async () => {
    const page = await adminAt('/admin/users')
    page.answer('getPolicy', policyOf('"1"'))
    page.answer('listServiceProviders', [])
    await start(page)

    await page.router.push('/admin/policy')
    await page.router.push('/admin/service-providers')
    await page.router.push('/admin/users')
    await settle()
    expect(page.called('getEntitlements')).toHaveLength(1)
  })

  test('read them anew on a page entered once they are stale, and show what an upgrade gives', async () => {
    vi.useFakeTimers({ toFake: ['Date'] })
    const page = await adminAt('/admin/users', FREE, HUB)
    page.answer('listServiceProviders', [])
    const wrapper = await start(page)
    expect(invitation(wrapper)).toBe('hub')

    vi.setSystemTime(Date.now() + 31_000)
    await page.router.push('/admin/service-providers')
    await settle()
    await page.router.push('/admin/users')
    await settle()
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(invitation(wrapper)).toBe('dialog')
  })

  test('while they cannot be read, show the free actions with the problem, and read them again on request', async () => {
    const page = await adminAt('/admin/users', refused(500) as unknown as Entitlements, HUB)
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="entitlements-failed"] [role="alert"]').text()).toContain('Something went wrong')
    expect(has(wrapper, '[data-testid="search-form"]')).toBe(true)
    expect(hasText(wrapper, 'Sign everyone out')).toBe(true)
    expect(invitation(wrapper)).toBe('none')
    expect(has(wrapper, '[data-testid="hub-action"]')).toBe(false)
    expect(has(wrapper, '[data-testid="user-count"]')).toBe(false)

    await click(wrapper, 'Read the plan again')
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(has(wrapper, '[data-testid="entitlements-failed"]')).toBe(false)
    expect(invitation(wrapper)).toBe('dialog')
  })

  test('a read without a live session leads to the login', async () => {
    const page = await adminAt('/admin/users', refused(401) as unknown as Entitlements)
    await start(page)
    expect(page.browser.assigned).toEqual(['/login/?return=%2Fconsole%2Fadmin%2Fusers'])
  })

  test('are not read for a user who is not an admin', async () => {
    const page = await consoleAt('/admin/users')
    page.answer('getSessions', sessionsOf())
    page.answer('getFactors', factorsWith())
    const wrapper = await start(page)
    expect(has(wrapper, '[data-testid="admins-only"]')).toBe(true)
    expect(page.called('getEntitlements')).toHaveLength(0)
  })

  test('a failed read anew keeps what was read before', async () => {
    const page = await adminAt('/admin/users', HUB, refused(503) as unknown as Entitlements)
    page.answer('inviteUser', refused(403, 'feature_required'))
    const wrapper = await start(page)

    await invite(wrapper)
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(invitation(wrapper)).toBe('dialog')
    expect(has(wrapper, '[data-testid="entitlements-failed"]')).toBe(false)
  })

  test('are forgotten at the logout', async () => {
    const page = await adminAt('/admin/users')
    page.answer('logout', undefined)
    await start(page)
    expect(page.queries.getQueryData(ENTITLEMENTS)).toEqual(HUB)

    await signOut()
    expect(page.queries.getQueryData(ENTITLEMENTS)).toBeUndefined()
  })

  test('a refusal for the plan reads the entitlements anew and hides what the plan no longer gives', async () => {
    const page = await adminAt('/admin/users', HUB, FREE)
    page.answer('inviteUser', refused(403, 'feature_required'))
    const wrapper = await start(page)

    await invite(wrapper)
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(document.querySelector('[data-testid="invite-form"]')).toBeNull()
    expect(invitation(wrapper)).toBe('hub')
    expect(explanation()?.textContent).toContain(en('hub.refused'))

    await closeExplanation()
    expect(explanation()).toBeNull()
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(wrapper.get('[role="alert"]').text()).toBe(consoleEn['problem.planLacksFeature'])
  })

  test('a refusal for the plan names it where the page still shows the action', async () => {
    const page = await adminAt(`/admin/service-providers/${SP}`, HUB, { ...HUB, features: ['CUSTOM_APPS'] })
    page.answer('getServiceProvider', { serviceProvider: provider, version: '"1"' })
    page.answer('listAssignedUsers', { users: [], next: null })
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    page.answer('saveServiceProviderSettings', refused(403, 'feature_required'))
    const wrapper = await start(page)

    await submit(wrapper, 'settings-form')
    expect(wrapper.get('[role="alert"]').text()).toBe(consoleEn['problem.planLacksFeature'])
    expect(explanation()?.textContent).toContain(en('hub.refused'))
  })

  test('a refusal of a read opens no explanation, only a change does', async () => {
    const page = await adminAt('/admin/policy', HUB)
    page.answer('getPolicy', refused(403, 'feature_required'))
    const wrapper = await start(page)
    expect(wrapper.get('[role="alert"]').text()).toBe(consoleEn['problem.planLacksFeature'])
    expect(explanation()).toBeNull()
  })

  test('a refusal for something else opens no explanation', async () => {
    const page = await adminAt('/admin/users', HUB)
    page.answer('inviteUser', refused(422))
    const wrapper = await start(page)

    await invite(wrapper)
    expect(bodyGet('[data-testid="invite-form"] [role="alert"]').text()).toBe(en('refused.invitation'))
    expect(explanation()).toBeNull()
    expect(page.called('getEntitlements')).toHaveLength(1)
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
  })

  test('an invitation opened anew starts empty, without the refusal of the one before', async () => {
    const page = await adminAt('/admin/users', HUB)
    page.answer('inviteUser', refused(422))
    const wrapper = await start(page)

    await invite(wrapper)
    await bodyGet('#invite-role').setValue('TENANT_ADMIN')
    inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
    await settle()
    expect(document.querySelector('[data-testid="invite-form"]')).toBeNull()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)

    await click(wrapper, 'Invite a user')
    expect((bodyGet('#invite-email').element as HTMLInputElement).value).toBe('')
    expect((bodyGet('#invite-role').element as HTMLSelectElement).value).toBe('USER')
    expect(document.querySelector('[data-testid="invite-form"] [role="alert"]')).toBeNull()
  })
})

describe('the features', () => {
  test('of the console are those it has pages for, out of every feature of the API', () => {
    expect(SHOWN_FEATURES).toEqual(['CONSOLE_USERS', 'CUSTOM_POLICY', 'CUSTOM_APPS', 'GROUPS', 'OUTBOUND_SCIM', 'DIRECTORY_IMPORT', 'CUSTOM_SUBDOMAIN'])
    expect(HUB.features).toEqual(expect.arrayContaining([...SHOWN_FEATURES]))
  })

  test('link a sales contact only through https or mail', () => {
    expect(salesLinkOf('mailto:sales@idp.test')).toBe('mailto:sales@idp.test')
    expect(salesLinkOf('https://idp.example/sales')).toBe('https://idp.example/sales')
    for (const contact of [null, undefined, '', 'http://idp.example', SCRIPT_URL, ' https://idp.example', 'HTTPS://idp.example']) {
      expect(salesLinkOf(contact)).toBeNull()
    }
  })
})

describe('the count of users', () => {
  test('is full at the limit and above it, as after a lowered limit, and never without one', () => {
    expect(isFull({ ...FREE, usage: { MAX_USERS: 99 } })).toBe(false)
    expect(isFull({ ...FREE, usage: { MAX_USERS: 100 } })).toBe(true)
    expect(isFull({ ...FREE, usage: { MAX_USERS: 150 } })).toBe(true)
    expect(isFull({ ...HUB, usage: { MAX_USERS: 100_000 } })).toBe(false)
  })
})

const MANAGED: Entitlements = { ...FREE, features: ['CONSOLE_USERS'] }

describe('users', () => {
  test('on HUB: the count without a limit or bar, the invitation and no Hub action', async () => {
    const wrapper = await start(await adminAt('/admin/users', HUB))
    const count = wrapper.get('[data-testid="user-count"]')
    expect(count.text()).toContain('Invited and active users')
    expect(count.text()).toContain('12, unlimited')
    expect(count.find('meter').exists()).toBe(false)
    expect(invitation(wrapper)).toBe('dialog')
    expect(has(wrapper, '[data-testid="hub-action"]')).toBe(false)
    expect(has(wrapper, '[data-testid="user-limit"]')).toBe(false)
    expect(banners(wrapper)).toHaveLength(0)
  })

  test('on FREE: N of 100, and a Hub action instead of the invitation, which asks the API nothing', async () => {
    const page = await adminAt('/admin/users', FREE)
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="user-count"]').text()).toContain('12 of 100')
    expect(wrapper.get('[data-testid="user-count"]').attributes('data-state')).toBe('normal')
    expect(has(wrapper, '[data-testid="user-limit"]')).toBe(false)
    expect(invitation(wrapper)).toBe('hub')
    expect(has(wrapper, '[data-testid="search-form"]')).toBe(true)
    expect(hasText(wrapper, 'Sign everyone out')).toBe(true)

    await click(wrapper, 'Invite a user Hub')
    expect(explanation()?.textContent).toContain(en('hub.feature.CONSOLE_USERS'))
    expect(document.querySelector('[data-testid="invite-form"]')).toBeNull()
    expect(page.called('inviteUser')).toHaveLength(0)
  })

  test('under the limit the invitation is offered, and the count warns from 90%', async () => {
    const wrapper = await start(await adminAt('/admin/users', { ...MANAGED, usage: { MAX_USERS: 99 } }))
    expect(invitation(wrapper)).toBe('dialog')
    expect(wrapper.get('[data-testid="user-count"]').attributes('data-state')).toBe('warning')
    expect(has(wrapper, '[data-testid="user-limit"]')).toBe(false)
  })

  test.each([100, 150])('at %s of 100 the invitation is replaced by the limit explanation, which asks the API nothing', async (used) => {
    const page = await adminAt('/admin/users', { ...MANAGED, usage: { MAX_USERS: used } })
    const wrapper = await start(page)
    const count = wrapper.get('[data-testid="user-count"]')
    expect(count.text()).toContain(`${used} of 100`)
    expect(count.attributes('data-state')).toBe('danger')
    expect(count.get('meter').attributes('value')).toBe('100')
    expect(wrapper.get('[data-testid="user-limit"]').text()).toBe(consoleEn['users.limit.FREE'])
    expect(invitation(wrapper)).toBe('limit')

    await click(wrapper, 'Invite a user')
    expect(explanation()?.textContent?.trim()).toBe(en('hub.limit.FREE'))
    expect(document.querySelector('[data-testid="invite-form"]')).toBeNull()
    expect(page.called('inviteUser')).toHaveLength(0)
  })

  test('at the limit on FREE without managing users the Hub action stays, since inviting is what the plan lacks', async () => {
    const wrapper = await start(await adminAt('/admin/users', { ...FREE, usage: { MAX_USERS: 100 } }))
    expect(wrapper.get('[data-testid="user-limit"]').text()).toBe(consoleEn['users.limit.FREE'])
    expect(invitation(wrapper)).toBe('hub')
  })

  test('at a limit on HUB, the banner and the explanation name the override, and the explanation the sales contact', async () => {
    const full: Entitlements = { ...HUB, limits: { MAX_USERS: 12 }, salesContact: 'mailto:sales@idp.test' }
    const wrapper = await start(await adminAt('/admin/users', full))
    expect(wrapper.get('[data-testid="user-limit"]').text()).toBe(consoleEn['users.limit.HUB'])
    expect(invitation(wrapper)).toBe('limit')
    await click(wrapper, 'Invite a user')
    expect(paragraphs()).toEqual([en('hub.limit.HUB'), en('hub.raiseLimit')])
    expect(document.querySelector('[data-testid="sales-contact"]')?.getAttribute('href')).toBe('mailto:sales@idp.test')
  })

  test('an invitation reads the count anew', async () => {
    const page = await adminAt('/admin/users', HUB, { ...HUB, usage: { MAX_USERS: 13 } })
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ status: 'INVITED' }))
    const wrapper = await start(page)

    await invite(wrapper)
    expect(page.called('getEntitlements')).toHaveLength(2)
    await page.router.push('/admin/users')
    await settle()
    expect(wrapper.get('[data-testid="user-count"]').text()).toContain('13, unlimited')
  })

  test('an invitation refused for a limit reached meanwhile reads the count anew and explains it in place of the form', async () => {
    const page = await adminAt('/admin/users', { ...MANAGED, usage: { MAX_USERS: 99 } }, { ...MANAGED, usage: { MAX_USERS: 100 } })
    page.answer('inviteUser', refused(409, 'user_limit_reached'))
    const wrapper = await start(page)

    await invite(wrapper)
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(document.querySelector('[data-testid="invite-form"]')).toBeNull()
    expect(explanation()?.textContent?.trim()).toBe(en('hub.limit.FREE'))
    expect(invitation(wrapper)).toBe('limit')
    expect(wrapper.get('[data-testid="user-limit"]').text()).toBe(consoleEn['users.limit.FREE'])
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
  })

  test('an invitation refused for the limit on HUB explains the override, with the sales contact', async () => {
    const room: Entitlements = { ...HUB, limits: { MAX_USERS: 13 }, salesContact: 'mailto:sales@idp.test' }
    const page = await adminAt('/admin/users', room, { ...room, usage: { MAX_USERS: 13 } })
    page.answer('inviteUser', refused(409, 'user_limit_reached'))
    const wrapper = await start(page)

    await invite(wrapper)
    expect(paragraphs()).toEqual([en('hub.limit.HUB'), en('hub.raiseLimit')])
    expect(document.querySelector('[data-testid="sales-contact"]')?.getAttribute('href')).toBe('mailto:sales@idp.test')
    expect(page.called('getEntitlements')).toHaveLength(2)
  })
})

describe('the card of a user on FREE', () => {
  test('has no role change for a user but a Hub action, and still blocks, resends and erases', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE)
    page.answer('getUser', cardWith({ status: 'INVITED' }))
    page.answer('resendInvitation', undefined)
    const wrapper = await start(page)

    expect(has(wrapper, '[data-testid="role-form"]')).toBe(false)
    expect(wrapper.get('[data-testid="user-role"]').text()).toBe('User')
    expect(wrapper.get('#role [data-testid="hub-action"]').text()).toBe('Make admin Hub')
    expect(wrapper.get('[data-testid="demotion-note"]').text()).toBe(en('hub.note.demotion'))
    expect(banners(wrapper)).toHaveLength(0)
    expect(hasText(wrapper, 'Erase user')).toBe(true)
    await click(wrapper, 'Send the invitation again')
    expect(page.called('resendInvitation')).toHaveLength(1)

    await click(wrapper, 'Make admin Hub')
    expect(explanation()?.textContent).toContain(en('hub.feature.CONSOLE_USERS'))
    expect(page.called('changeRole')).toHaveLength(0)
  })

  test('offers no promotion while the plan is unread, and still takes the admin role away', async () => {
    const page = await adminAt(`/admin/users/${ID}`, refused(503) as unknown as Entitlements)
    page.answer('getUser', cardWith())
    const wrapper = await start(page)
    expect(has(wrapper, '[data-testid="hub-action"]')).toBe(false)
    expect(has(wrapper, '[data-testid="role-form"]')).toBe(false)
    expect(has(wrapper, '[data-testid="demotion-note"]')).toBe(false)
    expect(hasText(wrapper, 'Block')).toBe(true)
  })

  test('of an admin takes the admin role away, refused only for the last admin, and then offers the Hub action', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE)
    page.answer('getUser', cardWith({ role: 'TENANT_ADMIN' }), cardWith())
    page.answer('changeRole', refused(422), undefined)
    const wrapper = await start(page)
    const hubActions = () => wrapper.findAll('[data-testid="hub-action"]').map((it) => it.text())
    expect(hubActions()).toEqual(['Add username Hub', `${en('user.letIn')} Hub`, `${en('user.join')} Hub`])
    expect(has(wrapper, '[data-testid="demotion-note"]')).toBe(true)

    await click(wrapper, 'Take the admin role away')
    expect(wrapper.get('[data-testid="role-form"] [role="alert"]').text()).toBe(en('refused.lastAdmin'))
    expect(wrapper.get('[data-testid="user-role"]').text()).toBe('Admin')

    await click(wrapper, 'Take the admin role away')
    expect(page.called('changeRole').map((it) => it.args)).toEqual([
      [ID, 'USER'],
      [ID, 'USER'],
    ])
    expect(wrapper.get('[data-testid="user-role"]').text()).toBe('User')
    expect(has(wrapper, '[data-testid="role-form"]')).toBe(false)
    expect(hubActions()).toContain('Make admin Hub')
  })

  test('blocking reads the count anew, and at the limit the Unblock is replaced by the explanation', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE, { ...FREE, usage: { MAX_USERS: 100 } })
    page.answer('getUser', cardWith(), cardWith({ status: 'BLOCKED' }))
    page.answer('blockUser', undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Block')
    await clickInBody('Block user')
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(unblocking(wrapper)).toBe('limit')
    expect(button(wrapper, 'Unblock').find('[data-testid="hub-badge"]').exists()).toBe(false)

    await click(wrapper, 'Unblock')
    expect(explanation()?.textContent?.trim()).toBe(en('hub.limit.FREE'))
    expect(page.called('unblockUser')).toHaveLength(0)
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Blocked')
  })

  test.each([
    [99, 'unblock'],
    [100, 'limit'],
    [150, 'limit'],
  ] as const)('with %s of 100 users offers to %s', async (used, offered) => {
    const page = await adminAt(`/admin/users/${ID}`, { ...FREE, usage: { MAX_USERS: used } })
    page.answer('getUser', cardWith({ status: 'BLOCKED' }))
    const wrapper = await start(page)
    expect(unblocking(wrapper)).toBe(offered)
  })

  test('at a limit on HUB the Unblock explains the override', async () => {
    const page = await adminAt(`/admin/users/${ID}`, { ...HUB, limits: { MAX_USERS: 12 } })
    page.answer('getUser', cardWith({ status: 'BLOCKED' }))
    const wrapper = await start(page)
    await click(wrapper, 'Unblock')
    expect(explanation()?.textContent?.trim()).toBe(en('hub.limit.HUB'))
    expect(page.called('unblockUser')).toHaveLength(0)
  })

  test('an unblock refused for a limit reached meanwhile says why and reads the count anew', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE, { ...FREE, usage: { MAX_USERS: 100 } })
    page.answer('getUser', cardWith({ status: 'BLOCKED' }))
    page.answer('unblockUser', refused(409, 'user_limit_reached'))
    const wrapper = await start(page)

    await click(wrapper, 'Unblock')
    expect(wrapper.get('[role="alert"]').text()).toBe(consoleEn['problem.usersFull'])
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Blocked')
    expect(explanation()?.textContent?.trim()).toBe(en('hub.limit.FREE'))
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(unblocking(wrapper)).toBe('limit')
  })

  test('unblocking reads the count anew', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE, { ...FREE, usage: { MAX_USERS: 13 } })
    page.answer('getUser', cardWith({ status: 'BLOCKED' }), cardWith())
    page.answer('unblockUser', undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Unblock')
    expect(page.called('unblockUser')).toHaveLength(1)
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Active')
  })

  test('erasing reads the count anew', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE)
    page.answer('getUser', cardWith())
    page.answer('eraseUser', undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Erase user')
    await clickInBody('Erase for good')
    expect(page.called('eraseUser')).toHaveLength(1)
    expect(page.called('getEntitlements')).toHaveLength(2)
  })
})

describe('the policy', () => {
  const readOnly = (wrapper: VueWrapper) =>
    wrapper.findAll('[data-testid="read-only-settings"] dt').map((it, index) => [it.text(), wrapper.findAll('[data-testid="read-only-settings"] dd')[index]?.text()])

  test('on FREE is shown as saved, as text with the banner, and only resets', async () => {
    const page = await adminAt('/admin/policy', FREE)
    page.answer('getPolicy', policyOf('"3"'), policyOf('"4"', { mfaForUsers: true, sessionIdleSeconds: 1800, sessionAbsoluteSeconds: 43200 }))
    page.answer('resetPolicy', '"4"')
    const wrapper = await start(page)

    expect(banners(wrapper)).toHaveLength(1)
    expect(banners(wrapper)[0]?.text()).toContain(en('hub.feature.CUSTOM_POLICY'))
    expect(has(wrapper, '[data-testid="policy-form"]')).toBe(false)
    expect(wrapper.findAll('input')).toHaveLength(0)
    expect(hasText(wrapper, 'Save policy')).toBe(false)
    expect(readOnly(wrapper)).toEqual([
      ['Users sign in with a second factor', 'No'],
      ['Everyone signs in with a passkey', 'No'],
      ['Idle timeout, minutes', '10'],
      ['Session lifetime, minutes', '60'],
    ])

    await click(wrapper, 'Reset to the defaults')
    expect(page.called('resetPolicy')).toHaveLength(0)
    expect(inBody('[role="alertdialog"]')[0]?.textContent).toContain(en('policy.resetConsequence'))
    await clickInBody('Reset the policy')
    expect(page.called('resetPolicy')[0]?.args).toEqual(['"3"'])
    expect(inBody('[role="alertdialog"]')).toHaveLength(0)
    expect(wrapper.get('[data-testid="policy-reset"]').text()).toBe('The policy is back at the defaults.')
    expect(readOnly(wrapper)).toEqual([
      ['Users sign in with a second factor', 'Yes'],
      ['Everyone signs in with a passkey', 'No'],
      ['Idle timeout, minutes', '30'],
      ['Session lifetime, minutes', '720'],
    ])
  })

  test('on FREE a reset cancelled in the dialog sends nothing', async () => {
    const page = await adminAt('/admin/policy', FREE)
    page.answer('getPolicy', policyOf('"3"'))
    const wrapper = await start(page)

    await click(wrapper, 'Reset to the defaults')
    await clickInBody('Cancel')
    expect(inBody('[role="alertdialog"]')).toHaveLength(0)
    expect(page.called('resetPolicy')).toHaveLength(0)
    expect(has(wrapper, '[data-testid="policy-reset"]')).toBe(false)
  })

  test('on FREE a reset over a change made meanwhile closes the dialog and offers to load it, then resets that version', async () => {
    const page = await adminAt('/admin/policy', FREE)
    page.answer('getPolicy', policyOf('"3"'), policyOf('"5"', { passkeyRequired: true }), policyOf('"6"', { mfaForUsers: true }))
    page.answer('resetPolicy', refused(412), '"6"')
    const wrapper = await start(page)

    await click(wrapper, 'Reset to the defaults')
    await clickInBody('Reset the policy')
    expect(inBody('[role="alertdialog"]')).toHaveLength(0)
    expect(wrapper.get('[data-testid="reset-conflict"]').text()).toContain(en('policy.resetConflict'))
    expect(has(wrapper, '[data-testid="policy-reset"]')).toBe(false)

    await click(wrapper, 'Load the current policy')
    expect(has(wrapper, '[data-testid="reset-conflict"]')).toBe(false)
    expect(readOnly(wrapper)[1]).toEqual(['Everyone signs in with a passkey', 'Yes'])
    await click(wrapper, 'Reset to the defaults')
    await clickInBody('Reset the policy')
    expect(page.called('resetPolicy')[1]?.args).toEqual(['"5"'])
    expect(wrapper.get('[data-testid="policy-reset"]').text()).toBe('The policy is back at the defaults.')
  })

  test('on HUB saves and resets, and a reset over a change made meanwhile offers to load it', async () => {
    const page = await adminAt('/admin/policy', HUB)
    page.answer('getPolicy', policyOf('"3"'), policyOf('"5"', { sessionIdleSeconds: 1200 }), policyOf('"6"'))
    page.answer('resetPolicy', refused(412), '"6"')
    const wrapper = await start(page)

    expect(banners(wrapper)).toHaveLength(0)
    expect(has(wrapper, '[data-testid="read-only-settings"]')).toBe(false)
    expect((wrapper.get('#idle-minutes').element as HTMLInputElement).disabled).toBe(false)
    expect(hasText(wrapper, 'Save policy')).toBe(true)

    await click(wrapper, 'Reset to the defaults')
    await clickInBody('Reset the policy')
    expect(inBody('[role="alertdialog"]')).toHaveLength(0)
    expect(wrapper.get('[data-testid="reset-conflict"]').text()).toContain('Someone else saved the policy')
    await click(wrapper, 'Load the current policy')
    expect(has(wrapper, '[data-testid="reset-conflict"]')).toBe(false)
    expect((wrapper.get('#idle-minutes').element as HTMLInputElement).value).toBe('20')
    await click(wrapper, 'Reset to the defaults')
    await clickInBody('Reset the policy')
    expect(page.called('resetPolicy')[1]?.args).toEqual(['"5"'])
    expect(wrapper.get('[data-testid="policy-reset"]').text()).toBe('The policy is back at the defaults.')
  })

  test('on HUB a reset clears the note of a save before it', async () => {
    const page = await adminAt('/admin/policy', HUB)
    page.answer('getPolicy', policyOf('"3"'), policyOf('"4"'), policyOf('"5"', { sessionIdleSeconds: 1800 }))
    page.answer('savePolicy', '"4"')
    page.answer('resetPolicy', '"5"')
    const wrapper = await start(page)

    await submit(wrapper, 'policy-form')
    expect(has(wrapper, '[data-testid="policy-saved"]')).toBe(true)
    await click(wrapper, 'Reset to the defaults')
    await clickInBody('Reset the policy')
    expect(page.called('resetPolicy')[0]?.args).toEqual(['"4"'])
    expect(has(wrapper, '[data-testid="policy-saved"]')).toBe(false)
    expect(has(wrapper, '[data-testid="policy-reset"]')).toBe(true)
    expect((wrapper.get('#idle-minutes').element as HTMLInputElement).value).toBe('30')
  })

  test('a reset after an old login leads to a fresh one from inside the dialog', async () => {
    const page = await adminAt('/admin/policy', FREE)
    page.answer('getPolicy', policyOf('"3"'))
    page.answer('resetPolicy', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)

    await click(wrapper, 'Reset to the defaults')
    await clickInBody('Reset the policy')
    expect(bodyGet('[role="alertdialog"] [role="alert"] a').attributes('href')).toBe(freshLoginTo('/admin/policy#defaults'))
    expect(has(wrapper, '[data-testid="reset-conflict"]')).toBe(false)
    expect(has(wrapper, '[data-testid="policy-reset"]')).toBe(false)
  })

  test('while the plan is unread shows the saved policy as text with the reset, which every plan has, and no form or Hub', async () => {
    const page = await consoleAt('/admin/policy')
    page.answer('getSessions', { ...sessionsOf(), role: 'TENANT_ADMIN' })
    page.answer('getFactors', factorsWith())
    page.answer('getEntitlements', refused(503))
    page.answer('getPolicy', policyOf('"3"'))
    const wrapper = await start(page)

    expect(has(wrapper, '[data-testid="policy-form"]')).toBe(false)
    expect(wrapper.get('[data-testid="read-only-settings"]').findAll('dd').map((it) => it.text())).toEqual(['No', 'No', '10', '60'])
    expect(banners(wrapper)).toHaveLength(0)
    expect(hasText(wrapper, 'Reset to the defaults')).toBe(true)
  })

  test('on FREE is in Russian, with the saved values and the reset of the language', async () => {
    const page = await consoleAt('/admin/policy', { languages: ['ru'] })
    page.answer('getSessions', { ...sessionsOf(), role: 'TENANT_ADMIN' })
    page.answer('getFactors', factorsWith())
    page.answer('getEntitlements', FREE)
    page.answer('getPolicy', policyOf('"3"', { passkeyRequired: true }))
    const wrapper = await start(page)

    const ru = textsIn('ru')
    expect(wrapper.get('h1').text()).toBe(ru('nav.policy'))
    expect(banners(wrapper)[0]?.text()).toContain(ru('hub.readOnly'))
    expect(readOnly(wrapper)).toEqual([
      [ru('policy.mfaForUsers'), 'Нет'],
      [ru('policy.passkeyRequired'), 'Да'],
      [ru('policy.idle'), '10'],
      [ru('policy.absolute'), '60'],
    ])
    expect(hasText(wrapper, ru('policy.reset'))).toBe(true)
  })
})
