import type { AdminClient, Entitlements, ServiceProvider, UserCard, VersionedPolicy } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, test } from 'vitest'
import { createApp } from 'vue'
import { PLAN_LACKS_FEATURE, USER_LIMIT_REACHED } from '../messages'
import { resettable } from '../store'
import { adminAt, button, click, FREE, HUB, refused, settle, submit } from '../testing'
import { USERS_FULL } from './admin'
import { useAdminStore } from './store'

let mounted: VueWrapper | null = null

afterEach(() => {
  mounted?.unmount()
  mounted = null
})

async function start(page: Awaited<ReturnType<typeof adminAt>>) {
  mounted = await page.start()
  return mounted
}

const ID = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'
const SP = '0b9f7e3c-5a1d-4c2e-8f6b-2d4a9c1e7b30'

const FULL: Entitlements = { ...FREE, usage: { MAX_USERS: 100 } }

const cardWith = (overrides: Partial<UserCard> = {}): UserCard => ({
  id: ID,
  email: 'carol@acme.test',
  name: null,
  role: 'USER',
  status: 'ACTIVE',
  serviceProviders: [],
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
}

const banners = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="hub-banner"]')
const has = (wrapper: VueWrapper, selector: string) => wrapper.find(selector).exists()
const hasText = (wrapper: VueWrapper, text: string) => wrapper.findAll('button').some((it) => it.text() === text)
const disabled = (wrapper: VueWrapper) => wrapper.findAll('fieldset').map((it) => (it.element as HTMLFieldSetElement).disabled)

describe('the store of the entitlements', () => {
  function admin(...answers: (Entitlements | Error)[]) {
    let calls = 0
    const pending: ((value: Entitlements) => void)[] = []
    const client = {
      getEntitlements: () => {
        const answer = answers[Math.min(calls++, answers.length - 1)]
        if (answer === undefined) return new Promise<Entitlements>((resolve) => pending.push(resolve))
        return answer instanceof Error ? Promise.reject(answer) : Promise.resolve(answer)
      },
    } as unknown as AdminClient
    return { client, calls: () => calls, pending }
  }

  beforeEach(() => {
    setActivePinia(createPinia())
  })

  test('reads once, however often it is asked, and anew only when told', async () => {
    const store = useAdminStore()
    const { client, calls } = admin(FREE, HUB)

    await Promise.all([store.loadEntitlements(client), store.loadEntitlements(client)])
    await store.loadEntitlements(client)
    expect(calls()).toBe(1)
    expect(store.entitlements).toEqual(FREE)
    expect(store.has('CONSOLE_USERS')).toBe(false)

    await store.loadEntitlements(client, true)
    expect(calls()).toBe(2)
    expect(store.has('CONSOLE_USERS')).toBe(true)
  })

  test('a failed first read is kept as the error, and a failed read anew keeps what was read before', async () => {
    const store = useAdminStore()
    const failing = admin(refused(500))
    await store.loadEntitlements(failing.client)
    expect(store.entitlements).toBeNull()
    expect(store.entitlementsError).toEqual(refused(500))
    expect(store.has('CUSTOM_APPS')).toBe(false)

    const recovering = admin(HUB, refused(503))
    await store.loadEntitlements(recovering.client)
    expect(store.entitlementsError).toBeNull()
    await store.loadEntitlements(recovering.client, true)
    expect(store.entitlements).toEqual(HUB)
    expect(store.entitlementsError).toEqual(refused(503))
  })

  test('forgets them with every other store, and a read that a logout overtook is dropped', async () => {
    const pinia = createPinia()
    const reset = resettable(pinia)
    createApp({}).use(pinia)
    setActivePinia(pinia)
    const store = useAdminStore()
    await store.loadEntitlements(admin(HUB).client)

    reset()
    expect(store.entitlements).toBeNull()

    const late = admin()
    const reading = store.loadEntitlements(late.client)
    reset()
    late.pending[0]?.(HUB)
    await reading
    expect(store.entitlements).toBeNull()
    expect(store.reading).toBeNull()
  })
})

describe('the admin pages', () => {
  test('read the entitlements once per session, across pages', async () => {
    const page = await adminAt('/admin/users')
    page.answer('getPolicy', policyOf('"1"'))
    page.answer('listServiceProviders', [])
    await start(page)

    await page.router.push('/admin/policy')
    await page.router.push('/admin/service-providers')
    await page.router.push('/admin/users')
    expect(page.called('getEntitlements')).toHaveLength(1)
  })

  test('show no page while the entitlements cannot be read, and read them again on the next visit', async () => {
    const page = await adminAt('/admin/users', refused(500) as unknown as Entitlements, FREE)
    const wrapper = await start(page)
    expect(wrapper.get('[role="alert"]').text()).toContain('Something went wrong')
    expect(has(wrapper, '[data-testid="search-form"]')).toBe(false)

    await page.router.push('/sessions')
    await page.router.push('/admin/users')
    await settle()
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(has(wrapper, '[data-testid="search-form"]')).toBe(true)
  })

  test('a refusal for the plan reads the entitlements anew and hides what the plan no longer gives', async () => {
    const page = await adminAt('/admin/users', HUB, FREE)
    page.answer('inviteUser', refused(403, 'feature_required'))
    const wrapper = await start(page)

    await wrapper.get('#invite-email').setValue('carol@acme.test')
    await submit(wrapper, 'invite-form')
    expect(page.called('getEntitlements')).toHaveLength(2)
    expect(has(wrapper, '[data-testid="invite-form"]')).toBe(false)
    expect(banners(wrapper)).toHaveLength(1)
  })

  test('a refusal for the plan names it where the page still shows the action', async () => {
    const page = await adminAt(`/admin/service-providers/${SP}`, HUB, { ...HUB, features: ['CUSTOM_APPS'] })
    page.answer('getServiceProvider', { serviceProvider: provider, version: '"1"' })
    page.answer('listAssignedUsers', [])
    page.answer('saveServiceProviderSettings', refused(403, 'feature_required'))
    const wrapper = await start(page)

    await submit(wrapper, 'settings-form')
    expect(wrapper.get('[role="alert"]').text()).toBe(PLAN_LACKS_FEATURE)
  })
})

describe('users', () => {
  test('on HUB: the count without a limit, the invitation and no banner', async () => {
    const wrapper = await start(await adminAt('/admin/users', HUB))
    expect(wrapper.get('[data-testid="user-count"]').text()).toBe('12 users, invited and active. Blocked users do not count.')
    expect(has(wrapper, '[data-testid="invite-form"]')).toBe(true)
    expect(banners(wrapper)).toHaveLength(0)
  })

  test('on FREE: N of 100, and the banner instead of the invitation', async () => {
    const wrapper = await start(await adminAt('/admin/users', FREE))
    expect(wrapper.get('[data-testid="user-count"]').text()).toContain('12 of 100 users')
    expect(has(wrapper, '[data-testid="user-limit"]')).toBe(false)
    expect(has(wrapper, '[data-testid="invite-form"]')).toBe(false)
    expect(banners(wrapper).map((it) => it.text())).toEqual([expect.stringContaining('Available in the hub. Inviting users')])
    expect(has(wrapper, '[data-testid="search-form"]')).toBe(true)
    expect(hasText(wrapper, 'Sign everyone out')).toBe(true)
  })

  test('at the limit the page says that nobody can be invited or unblocked', async () => {
    const wrapper = await start(await adminAt('/admin/users', FULL))
    expect(wrapper.get('[data-testid="user-count"]').text()).toContain('100 of 100 users')
    expect(wrapper.get('[data-testid="user-limit"]').text()).toBe(USERS_FULL)
  })

  test('an invitation refused for the limit names it and reads the count anew', async () => {
    const page = await adminAt('/admin/users', { ...FULL, features: ['CONSOLE_USERS'] })
    page.answer('inviteUser', refused(409, 'user_limit_reached'))
    const wrapper = await start(page)

    await wrapper.get('#invite-email').setValue('carol@acme.test')
    await submit(wrapper, 'invite-form')
    expect(wrapper.get('[data-testid="invite-form"] [role="alert"]').text()).toBe(USER_LIMIT_REACHED)
    expect(page.called('getEntitlements')).toHaveLength(2)
  })
})

describe('the card of a user on FREE', () => {
  test('has no role change, and still blocks, resends and erases', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE)
    page.answer('getUser', cardWith({ status: 'INVITED' }))
    page.answer('resendInvitation', undefined)
    const wrapper = await start(page)

    expect(has(wrapper, '[data-testid="role-form"]')).toBe(false)
    expect(wrapper.get('[data-testid="user-role"]').text()).toBe('User')
    expect(banners(wrapper)).toHaveLength(1)
    expect(hasText(wrapper, 'Erase user')).toBe(true)
    await click(wrapper, 'Send the invitation again')
    expect(page.called('resendInvitation')).toHaveLength(1)
  })

  test('blocking reads the count anew, and an unblock over the limit says why', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE, FULL)
    page.answer('getUser', cardWith(), cardWith({ status: 'BLOCKED' }))
    page.answer('blockUser', undefined)
    page.answer('unblockUser', refused(409, 'user_limit_reached'))
    const wrapper = await start(page)

    await click(wrapper, 'Block')
    expect(page.called('getEntitlements')).toHaveLength(2)
    await click(wrapper, 'Unblock')
    expect(wrapper.get('[role="alert"]').text()).toBe(USER_LIMIT_REACHED)
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Blocked')
  })

  test('erasing reads the count anew', async () => {
    const page = await adminAt(`/admin/users/${ID}`, FREE)
    page.answer('getUser', cardWith())
    page.answer('eraseUser', undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Erase user')
    await click(wrapper, 'Erase for good')
    expect(page.called('eraseUser')).toHaveLength(1)
    expect(page.called('getEntitlements')).toHaveLength(2)
  })
})

describe('the policy', () => {
  test('on FREE is shown as saved, read-only with the banner, and only resets', async () => {
    const page = await adminAt('/admin/policy', FREE)
    page.answer('getPolicy', policyOf('"3"'), policyOf('"4"', { mfaForUsers: true, sessionIdleSeconds: 1800, sessionAbsoluteSeconds: 43200 }))
    page.answer('resetPolicy', '"4"')
    const wrapper = await start(page)

    expect(banners(wrapper)).toHaveLength(1)
    expect(disabled(wrapper)).toEqual([true, true])
    expect((wrapper.get('#idle-minutes').element as HTMLInputElement).value).toBe('10')
    expect(hasText(wrapper, 'Save policy')).toBe(false)

    await click(wrapper, 'Reset to the defaults')
    expect(page.called('resetPolicy')).toHaveLength(0)
    await click(wrapper, 'Reset the policy')
    expect(page.called('resetPolicy')[0]?.args).toEqual(['"3"'])
    expect(wrapper.get('[data-testid="policy-reset"]').text()).toBe('The policy is back at the defaults.')
    expect((wrapper.get('#idle-minutes').element as HTMLInputElement).value).toBe('30')
  })

  test('on HUB saves and resets, and a reset over a change made meanwhile offers to load it', async () => {
    const page = await adminAt('/admin/policy', HUB)
    page.answer('getPolicy', policyOf('"3"'), policyOf('"5"'))
    page.answer('resetPolicy', refused(412), '"6"')
    const wrapper = await start(page)

    expect(banners(wrapper)).toHaveLength(0)
    expect(disabled(wrapper)).toEqual([false, false])
    expect(hasText(wrapper, 'Save policy')).toBe(true)

    await click(wrapper, 'Reset to the defaults')
    await click(wrapper, 'Reset the policy')
    expect(wrapper.get('[data-testid="reset-conflict"]').text()).toContain('Someone else saved the policy')
    await click(wrapper, 'Load the current policy')
    expect(has(wrapper, '[data-testid="reset-conflict"]')).toBe(false)
    await click(wrapper, 'Reset to the defaults')
    await click(wrapper, 'Reset the policy')
    expect(page.called('resetPolicy')[1]?.args).toEqual(['"5"'])
  })

  test('a reset after an old login leads to a fresh one', async () => {
    const page = await adminAt('/admin/policy', FREE)
    page.answer('getPolicy', policyOf('"3"'))
    page.answer('resetPolicy', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)

    await click(wrapper, 'Reset to the defaults')
    await click(wrapper, 'Reset the policy')
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe('/login/?reauthenticate')
  })
})

describe('services', () => {
  test('on FREE are listed, and the banner stands instead of connecting one', async () => {
    const page = await adminAt('/admin/service-providers', FREE)
    page.answer('listServiceProviders', [{ id: SP, entityId: provider.entityId, name: 'Wiki' }])
    const wrapper = await start(page)

    expect(wrapper.findAll('[data-testid="service-provider-item"]')).toHaveLength(1)
    expect(has(wrapper, '[data-testid="import-form"]')).toBe(false)
    expect(banners(wrapper).map((it) => it.text())).toEqual([expect.stringContaining('Connecting your own services')])
  })

  test('on FREE a card shows the saved settings and the users read-only, with nothing to change', async () => {
    const page = await adminAt(`/admin/service-providers/${SP}`, FREE)
    page.answer('getServiceProvider', { serviceProvider: provider, version: '"1"' })
    page.answer('listAssignedUsers', [{ id: ID, role: 'USER', status: 'ACTIVE' }])
    const wrapper = await start(page)

    expect(banners(wrapper)).toHaveLength(2)
    expect(disabled(wrapper)[0]).toBe(true)
    expect((wrapper.get('#sp-name-id').element as HTMLSelectElement).value).toBe('EMAIL')
    expect(wrapper.get('[data-testid="assigned-user"]').text()).toContain(`User ${ID}`)
    expect(has(wrapper, 'input[name="revoke"]')).toBe(false)
    for (const name of ['Save settings', 'Revoke selected', 'Remove service', 'Add']) expect(hasText(wrapper, name)).toBe(false)
    expect(has(wrapper, '[data-testid="pick-form"]')).toBe(false)
  })

  test('with only CONSOLE_USERS granted, users are assigned and the settings stay read-only', async () => {
    const page = await adminAt(`/admin/service-providers/${SP}`, { ...FREE, features: ['CONSOLE_USERS'] })
    page.answer('getServiceProvider', { serviceProvider: provider, version: '"1"' })
    page.answer('listAssignedUsers', [{ id: ID, role: 'USER', status: 'ACTIVE' }])
    const wrapper = await start(page)

    expect(banners(wrapper)).toHaveLength(1)
    expect(has(wrapper, '[data-testid="pick-form"]')).toBe(true)
    expect(button(wrapper, 'Revoke selected').exists()).toBe(true)
    expect(hasText(wrapper, 'Remove service')).toBe(false)
  })
})
