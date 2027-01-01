import type { Entitlements, UserCard, VersionedPolicy } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import {
  adminAt,
  bodyButton,
  bodyGet,
  button,
  click,
  clickInBody,
  consoleAt,
  en,
  factorsWith,
  FREE,
  freshLoginTo,
  hasButton,
  HUB,
  inBody,
  type Operation,
  refused,
  sessionsOf,
  settle,
} from '../testing'
import { timeoutsRefused } from './admin'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const ADMIN_OPERATIONS: Operation[] = [
  'listUsers',
  'listLinkUsers',
  'countAwaitingLink',
  'searchUsers',
  'inviteUser',
  'getUser',
  'resendInvitation',
  'issueActivationLinks',
  'issueResetLink',
  'changeRole',
  'changeUsername',
  'blockUser',
  'unblockUser',
  'resetMfa',
  'eraseUser',
  'endUserSessions',
  'endAllSessions',
  'getEntitlements',
  'getPolicy',
  'savePolicy',
  'resetPolicy',
  'listServiceProviders',
  'registerServiceProvider',
  'getServiceProvider',
  'saveServiceProviderSettings',
  'removeServiceProvider',
  'listAssignedUsers',
  'assignUsers',
  'unassignUsers',
  'listGroups',
  'createGroup',
  'getGroup',
  'changeGroup',
  'deleteGroup',
  'listGroupMembers',
  'addGroupMembers',
  'removeGroupMembers',
  'listAssignedGroups',
  'assignGroups',
  'unassignGroups',
  'getDirectory',
  'createDirectoryToken',
  'revokeDirectoryToken',
  'disconnectDirectory',
  'getLatestUserImport',
  'uploadUserImport',
  'startUserImport',
  'cancelUserImport',
  'listSigningKeys',
  'startKeyRotation',
  'completeKeyRotation',
  'readAuditJournal',
]

const ID = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'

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
  policy: { mfaForUsers: true, passkeyRequired: false, sessionIdleSeconds: 1800, sessionAbsoluteSeconds: 43200, ...overrides },
  version,
})

async function start(page: Awaited<ReturnType<typeof consoleAt>>) {
  mounted = await page.start()
  return mounted
}

async function submit(wrapper: VueWrapper, form: string) {
  await wrapper.get(`[data-testid="${form}"]`).trigger('submit')
  await settle()
}

const notice = (wrapper: VueWrapper) => wrapper.get('[data-testid="admin-notice"]').text()

const dialog = () => document.querySelector<HTMLElement>('[role="alertdialog"], [role="dialog"]')

async function submitInvitation() {
  await bodyGet('[data-testid="invite-form"]').trigger('submit')
  await settle()
}

async function openInvitation(wrapper: VueWrapper, email: string, role: string | null = null) {
  await click(wrapper, 'Invite a user')
  await bodyGet('#invite-email').setValue(email)
  if (role !== null) await bodyGet('#invite-role').setValue(role)
  await submitInvitation()
}

describe('the admin pages', () => {
  test('are offered to an admin from every page', async () => {
    const wrapper = await start(await adminAt('/sessions'))
    const links = wrapper.get('[data-testid="admin-nav"]').findAll('a')
    expect(links.map((it) => [it.text(), it.attributes('href')])).toEqual([
      ['Overview', '/console/'],
      ['Users', '/console/admin/users'],
      ['Groups', '/console/admin/groups'],
      ['Directory sync', '/console/admin/directory'],
      ['Services', '/console/admin/service-providers'],
      ['Sign-in policy', '/console/admin/policy'],
      ['Audit log', '/console/admin/audit'],
      ['Plan', '/console/admin/plan'],
    ])
  })

  test('lead to the overview first', async () => {
    const page = await adminAt('/admin')
    await start(page)
    expect(page.router.currentRoute.value.name).toBe('home')
  })

  test.each([
    '/admin/users',
    `/admin/users/${ID}`,
    '/admin/policy',
    '/admin/service-providers',
    `/admin/service-providers/${ID}`,
    '/admin/signing-keys',
    `/admin/audit?targetType=USER&targetId=${ID}`,
  ])(
    'are hidden from a user who is no admin, and %s asks the admin API nothing',
    async (path) => {
      const page = await consoleAt(path)
      page.answer('getSessions', sessionsOf())
      const wrapper = await start(page)
      expect(wrapper.find('[data-testid="admin-nav"]').exists()).toBe(false)
      expect(wrapper.get('[data-testid="admins-only"]').text()).toContain('for the admins')
      expect(page.calls.filter((it) => ADMIN_OPERATIONS.includes(it.operation as Operation))).toEqual([])
    },
  )

  test('a refusal of the API is shown, since the role may have changed since the page was read', async () => {
    const page = await adminAt('/admin/policy')
    page.answer('getPolicy', refused(403))
    const wrapper = await start(page)
    expect(wrapper.get('[role="alert"]').text()).toContain('Something went wrong')
    expect(wrapper.find('[data-testid="policy-form"]').exists()).toBe(false)
  })
})

describe('users', () => {
  test('are found only by the whole email or username, which goes to the API as typed without spaces', async () => {
    const page = await adminAt('/admin/users')
    page.answer('searchUsers', [{ id: ID, role: 'TENANT_ADMIN', status: 'BLOCKED' }], [])
    const wrapper = await start(page)

    await wrapper.get('#search-login').setValue(' carol@acme.test ')
    await submit(wrapper, 'search-form')
    expect(page.called('searchUsers')[0]?.args).toEqual(['carol@acme.test'])
    const hit = wrapper.get('[data-testid="found-user"]')
    expect(hit.text()).toContain('carol@acme.test')
    expect(hit.text()).toContain('Admin')
    expect(hit.text()).toContain('Blocked')
    expect(hit.findAll('a')).toHaveLength(1)
    expect(hit.get('a').attributes('href')).toBe(`/console/admin/users/${ID}`)

    await wrapper.get('#search-login').setValue('carol@acme')
    await submit(wrapper, 'search-form')
    expect(wrapper.find('[data-testid="found-user"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="no-user"]').text()).toBe('No user has the email or username carol@acme.')
  })

  test('are found by a username too, in a field that takes one', async () => {
    const page = await adminAt('/admin/users')
    page.answer('searchUsers', [{ id: ID, role: 'USER', status: 'INVITED' }], [])
    const wrapper = await start(page)
    const field = wrapper.get('#search-login')
    expect([field.attributes('type'), field.attributes('autocapitalize')]).toEqual(['text', 'none'])

    await field.setValue(' 00123 ')
    await submit(wrapper, 'search-form')
    expect(page.called('searchUsers')[0]?.args).toEqual(['00123'])
    expect(wrapper.get('[data-testid="found-user"]').text()).toContain('00123')

    await field.setValue('0012')
    await submit(wrapper, 'search-form')
    expect(wrapper.get('[data-testid="no-user"]').text()).toBe('No user has the email or username 0012.')
  })

  const listedUser = (id: string, email = `${id}@acme.test`) => ({ id, email, username: null, name: null, role: 'USER', status: 'INVITED' })

  test('are listed with address, name, role and status', async () => {
    const page = await adminAt('/admin/users')
    page.answer('listUsers', { users: [{ id: ID, email: 'carol@acme.test', username: 'carol-7', name: 'Carol Chan', role: 'TENANT_ADMIN', status: 'ACTIVE' }, listedUser('u2')], total: 2 })
    const wrapper = await start(page)
    expect(page.called('searchUsers')).toHaveLength(0)
    expect(page.called('listUsers').map((it) => it.args)).toEqual([[{}, 0]])
    const [carol, other] = wrapper.findAll('[data-testid="listed-user"]')
    for (const shown of ['carol@acme.test', 'Carol Chan', 'Admin', 'Active']) expect(carol?.text()).toContain(shown)
    expect(carol?.get('a').attributes('href')).toBe(`/console/admin/users/${ID}`)
    expect(other?.text()).toContain('Not given')
    expect(wrapper.find('[data-testid="pager-range"]').exists()).toBe(false)
  })

  test('without an email are marked where the list shows who gets into a service that needs one', async () => {
    const users = [{ ...listedUser(ID), email: null, username: '00123' }, listedUser('u2')]
    const marks = async (nameIdFormat: string) => {
      const page = await adminAt('/admin/users?service=s1')
      page.answer('listUsers', { users, total: 2 })
      page.answer('getServiceProvider', { version: '"1"', serviceProvider: { id: 's1', settings: { nameIdFormat } } })
      const wrapper = await start(page)
      expect(page.called('getServiceProvider').map((it) => it.args)).toEqual([['s1']])
      const marked = wrapper.findAll('[data-testid="listed-user"]').map((it) => it.find('[data-testid="lacks-email"]').exists())
      wrapper.unmount()
      return marked
    }
    expect(await marks('EMAIL')).toEqual([true, false])
    expect(await marks('PERSISTENT')).toEqual([false, false])

    const page = await adminAt('/admin/users')
    page.answer('listUsers', { users, total: 2 })
    expect((await start(page)).find('[data-testid="lacks-email"]').exists()).toBe(false)
    expect(page.called('getServiceProvider')).toEqual([])
  })

  test('without an email go by their username, in the list, on the card and once erased', async () => {
    const page = await adminAt('/admin/users')
    page.answer('listUsers', { users: [{ ...listedUser(ID), email: null, username: '00123' }], total: 1 })
    page.answer('getUser', cardWith({ email: null, username: '00123' }))
    page.answer('eraseUser', undefined)
    const wrapper = await start(page)
    const row = wrapper.get('[data-testid="listed-user"]')
    expect(row.get('a').text()).toBe('00123')
    expect(row.get('input[name="select"]').attributes('aria-label')).toBe(en('users.selectNamed', { login: '00123' }))

    await row.get('a').trigger('click')
    await settle()
    expect(wrapper.get('[data-testid="user-login"]').text()).toBe('00123')

    await click(wrapper, 'Erase user')
    expect(dialog()?.textContent).toContain('Erase 00123 for good?')
    await clickInBody('Erase for good')
    expect(notice(wrapper)).toBe('00123 is erased.')
  })

  test('come in pages, which the address names and a filter takes back to the first', async () => {
    const page = await adminAt('/admin/users?status=INVITED&page=2')
    page.answer('listUsers', { users: [listedUser('u51')], total: 101 }, { users: [listedUser('u101')], total: 101 }, { users: [listedUser('u1')], total: 101 })
    const wrapper = await start(page)
    expect(page.called('listUsers')[0]?.args).toEqual([{ status: 'INVITED' }, 50])
    expect(wrapper.get('[data-testid="pager-range"]').text()).toBe('51–100 of 101')

    await click(wrapper, 'Next')
    expect(page.router.currentRoute.value.query).toEqual({ status: 'INVITED', page: '3' })
    expect(page.called('listUsers')[1]?.args).toEqual([{ status: 'INVITED' }, 100])
    expect(wrapper.get('[data-testid="pager-range"]').text()).toBe('101–101 of 101')
    expect(button(wrapper, 'Next').attributes('disabled')).toBeDefined()
    expect(document.activeElement?.getAttribute('aria-label')).toBe(en('users.listTitle'))

    await wrapper.get('#filter-role').setValue('USER')
    await settle()
    expect(page.router.currentRoute.value.query).toEqual({ status: 'INVITED', role: 'USER' })
    expect(page.called('listUsers')[2]?.args).toEqual([{ role: 'USER', status: 'INVITED' }, 0])
    expect(button(wrapper, 'Back').attributes('disabled')).toBeDefined()
  })

  test('of a page past the end give way to the last one there is, and what is no page is the first', async () => {
    const page = await adminAt('/admin/users?page=9')
    page.answer('listUsers', { users: [], total: 60 }, { users: [listedUser('u51')], total: 60 })
    const wrapper = await start(page)
    expect(page.router.currentRoute.value.query).toEqual({ page: '2' })
    expect(wrapper.get('[data-testid="pager-range"]').text()).toBe('51–60 of 60')
    wrapper.unmount()

    const other = await adminAt('/admin/users?page=-3')
    await start(other)
    expect(other.called('listUsers')[0]?.args[1]).toBe(0)
  })

  test('are narrowed by what the address of the page says, which each choice changes', async () => {
    const page = await adminAt('/admin/users?role=USER&status=nonsense&group=g1')
    page.answer('listGroups', [{ id: 'g1', name: 'Sales', description: null, members: 1, managed: false }])
    page.answer('listServiceProviders', [{ id: 's1', name: 'Wiki', entityId: 'https://wiki.example', product: true, enabled: true }])
    const wrapper = await start(page)
    expect(page.called('listUsers')[0]?.args[0]).toEqual({ role: 'USER', groupId: 'g1' })
    expect((wrapper.get('#filter-role').element as HTMLSelectElement).value).toBe('USER')
    expect(wrapper.get('#filter-group').text()).toContain('Sales')
    expect(wrapper.get('[data-testid="no-listed-users"]').text()).toContain(en('users.nobodyMatches'))

    await wrapper.get('#filter-service').setValue('s1')
    await settle()
    await wrapper.get('#filter-role').setValue('')
    await settle()
    expect(page.router.currentRoute.value.query).toEqual({ status: 'nonsense', group: 'g1', service: 's1' })
    expect(page.called('listUsers').at(-1)?.args[0]).toEqual({ groupId: 'g1', serviceProviderId: 's1' })
  })

  test('of a group that is gone lead back to everyone', async () => {
    const page = await adminAt('/admin/users?group=g1')
    page.answer('listUsers', refused(404), { users: [], total: 0 })
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="filter-gone"]').text()).toContain(en('users.filterGone'))
    expect(wrapper.get('[data-testid="filter-gone"] a').attributes('href')).toBe('/console/admin/users')
  })

  test('that cannot be read say so, and the page still finds and invites', async () => {
    const page = await adminAt('/admin/users')
    page.answer('listUsers', refused(500))
    const wrapper = await start(page)
    expect(wrapper.get('[role="alert"]').text()).toContain('Something went wrong')
    expect(wrapper.find('[data-testid="filter-gone"]').exists()).toBe(false)
    expect(wrapper.find('#search-login').exists()).toBe(true)
    expect(hasButton(wrapper, 'Invite a user')).toBe(true)
  })

  describe('chosen in the list', () => {
    const DAVE = '9a1e6c42-3f0b-4d8e-b7a5-1c2d3e4f5a60'
    const person = (id: string, email: string) => ({ id, email, username: null, name: null, role: 'USER', status: 'ACTIVE' })
    const group = (id: string, name: string, managed = false) => ({ id, name, description: null, members: 0, managed })

    async function listed(...entitlements: Entitlements[]) {
      const page = await adminAt('/admin/users', ...entitlements)
      page.answer('listUsers', { users: [person(ID, 'carol@acme.test'), person(DAVE, 'dave@acme.test')], total: 2 })
      page.answer('listGroups', [group('g1', 'Sales'), group('g2', 'From Entra ID', true)])
      page.answer('listServiceProviders', [{ id: 's1', name: 'Wiki', entityId: 'https://wiki.example', product: true, enabled: true }])
      return page
    }
    const giving = (wrapper: VueWrapper) => wrapper.get('[data-testid="give-form"] button')

    test('get a service or a group at once, but no group that the directory manages', async () => {
      const page = await listed()
      page.answer('assignUsers', undefined)
      page.answer('addGroupMembers', undefined)
      const wrapper = await start(page)
      expect(wrapper.find('[data-testid="give-form"]').exists()).toBe(false)

      await wrapper.get('[aria-label="Select dave@acme.test"]').setValue(true)
      expect(wrapper.findAll('[name="give-target"] option').map((it) => it.text())).toEqual([en('users.givePick'), 'Wiki', 'Sales'])
      await wrapper.get('[name="give-target"]').setValue('service:s1')
      expect(giving(wrapper).text()).toBe('Give access to 1 user')
      await submit(wrapper, 'give-form')
      expect(page.called('assignUsers')[0]?.args).toEqual(['s1', [DAVE]])
      expect(wrapper.get('[data-testid="given"]').text()).toBe('1 user is assigned to Wiki now.')
      expect(wrapper.find('[data-testid="give-form"]').exists()).toBe(false)

      await wrapper.get('[name="select-all"]').setValue(true)
      await wrapper.get('[name="give-target"]').setValue('group:g1')
      await submit(wrapper, 'give-form')
      expect(page.called('addGroupMembers')[0]?.args).toEqual(['g1', [ID, DAVE]])
      expect(wrapper.get('[data-testid="given"]').text()).toBe('2 users are in the group Sales now.')
    })

    test('stay chosen when it is refused, and an old login leads to a fresh one', async () => {
      const page = await listed()
      page.answer('assignUsers', refused(403, 'reauthentication_required'), refused(404))
      const wrapper = await start(page)
      await wrapper.get('[name="select-all"]').setValue(true)
      await wrapper.get('[name="give-target"]').setValue('service:s1')
      await submit(wrapper, 'give-form')
      expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo('/admin/users'))
      expect(giving(wrapper).text()).toBe('Give access to 2 users')

      await submit(wrapper, 'give-form')
      expect(wrapper.text()).toContain(en('refused.userGone'))
      expect(wrapper.find('[data-testid="given"]').exists()).toBe(false)
    })

    test('are forgotten once the list is narrowed otherwise, so nobody gets access unseen', async () => {
      const wrapper = await start(await listed())
      await wrapper.get('[name="select-all"]').setValue(true)
      await wrapper.get('#filter-role').setValue('USER')
      await settle()
      expect(wrapper.find('[data-testid="give-form"]').exists()).toBe(false)
      expect((wrapper.get('[name="select-all"]').element as HTMLInputElement).checked).toBe(false)
    })

    test('get what the plan has: nothing on FREE, groups alone with GROUPS', async () => {
      const free = await start(await listed(FREE))
      expect(free.find('[data-testid="hub-action"]').text()).not.toContain(en('users.give'))
      await free.get('[name="select-all"]').setValue(true)
      expect(free.find('[data-testid="give-form"]').exists()).toBe(false)
      expect(free.text()).toContain(en('users.give'))
      free.unmount()

      const wrapper = await start(await listed({ ...FREE, features: ['GROUPS'] }))
      await wrapper.get('[name="select-all"]').setValue(true)
      expect(wrapper.findAll('[name="give-target"] option').map((it) => it.text())).toEqual([en('users.givePick'), 'Sales'])
    })
  })

  test('a failed search says so, and finds nobody', async () => {
    const page = await adminAt('/admin/users')
    page.answer('searchUsers', refused(500))
    const wrapper = await start(page)
    await wrapper.get('#search-login').setValue('carol@acme.test')
    await submit(wrapper, 'search-form')
    expect(wrapper.get('[role="alert"]').text()).toContain('Something went wrong')
    expect(wrapper.find('[data-testid="found-user"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="no-user"]').exists()).toBe(false)
  })

  test('the header names the page, counts the users and offers the invitation', async () => {
    const wrapper = await start(await adminAt('/admin/users'))
    expect(wrapper.get('h1').text()).toBe('Users')
    const header = wrapper.get('.page-header')
    expect(header.text()).toContain(en('users.description'))
    expect(header.find('[data-testid="user-count"]').exists()).toBe(true)
    expect(header.findAll('button').map((it) => it.text())).toEqual(['Invite a user'])
  })

  test('an invitation leads to the card of the new user, which says the mail is on its way', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ status: 'INVITED', role: 'TENANT_ADMIN' }))
    const wrapper = await start(page)

    await openInvitation(wrapper, 'carol@acme.test', 'TENANT_ADMIN')
    expect(page.called('inviteUser')[0]?.args).toEqual([{ email: 'carol@acme.test', role: 'TENANT_ADMIN' }])
    expect(page.router.currentRoute.value.fullPath).toBe(`/admin/users/${ID}`)
    expect(notice(wrapper)).toBe('An invitation is on its way to carol@acme.test.')
    expect(wrapper.get('[data-testid="user-status"]').text()).toContain('Invited')
    expect(dialog()).toBeNull()
  })

  test('a new user without an email needs a username, and the page asks for the QR code in place of a mail', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ status: 'INVITED', email: null, username: '00123', name: 'Dan Doe' }))
    page.answer('issueActivationLinks', refused(503))
    const wrapper = await start(page)

    await click(wrapper, 'Invite a user')
    await bodyGet('#invite-name').setValue(' Dan Doe ')
    await bodyGet('#invite-username').setValue(' 00123 ')
    await submitInvitation()
    expect(page.called('inviteUser')[0]?.args).toEqual([{ name: 'Dan Doe', username: '00123', role: 'USER' }])
    expect(notice(wrapper)).toBe(en('notice.added', { name: '00123' }))
    expect(wrapper.get('[data-testid="user-login"]').text()).toBe('00123')
  })

  test('a new user may have both logins, and gets the mail', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ status: 'INVITED', username: 'carol.7' }))
    const wrapper = await start(page)

    await click(wrapper, 'Invite a user')
    await bodyGet('#invite-email').setValue('carol@acme.test')
    await bodyGet('#invite-username').setValue('carol.7')
    await submitInvitation()
    expect(page.called('inviteUser')[0]?.args).toEqual([{ email: 'carol@acme.test', username: 'carol.7', role: 'USER' }])
    expect(notice(wrapper)).toBe(en('notice.invited', { name: 'carol@acme.test' }))
  })

  test('one press after another creates one user', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', new Promise(() => undefined))
    const wrapper = await start(page)
    await click(wrapper, 'Invite a user')
    await bodyGet('#invite-username').setValue('00123')
    const press = async () => {
      bodyGet<HTMLButtonElement>('[data-testid="invite-form"] button[type="submit"]').element.click()
      await settle()
    }
    await press()
    await press()
    expect(page.called('inviteUser')).toHaveLength(1)
    expect(bodyGet<HTMLButtonElement>('[data-testid="invite-form"] button[type="submit"]').element.disabled).toBe(true)
  })

  test('nobody is created without a login, and the page says so at the field', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ status: 'INVITED' }))
    const wrapper = await start(page)
    const problem = () => inBody('#invite-email-error').map((it) => it.textContent)

    await click(wrapper, 'Invite a user')
    expect(problem()).toEqual([])
    await bodyGet('#invite-name').setValue('Dan Doe')
    await bodyGet('#invite-username').setValue('  ')
    await submitInvitation()
    expect(page.called('inviteUser')).toHaveLength(0)
    expect(problem()).toEqual([en('users.loginMissing')])
    expect(document.activeElement?.id).toBe('invite-email')

    await bodyGet('#invite-username').setValue('00123')
    expect(problem()).toEqual([])
  })

  test('a new admin needs an email, whatever the username', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', { id: ID })
    page.answer('getUser', cardWith({ status: 'INVITED', role: 'TENANT_ADMIN', username: '00123' }))
    const wrapper = await start(page)

    await click(wrapper, 'Invite a user')
    await bodyGet('#invite-username').setValue('00123')
    await bodyGet('#invite-role').setValue('TENANT_ADMIN')
    expect(bodyGet('#invite-email-hint').text()).toBe(en('users.adminNeedsEmail'))
    await submitInvitation()
    expect(page.called('inviteUser')).toHaveLength(0)
    expect(bodyGet('#invite-email-error').text()).toBe(en('users.adminNeedsEmail'))

    await bodyGet('#invite-email').setValue('dan@acme.test')
    await submitInvitation()
    expect(page.called('inviteUser')[0]?.args).toEqual([{ email: 'dan@acme.test', username: '00123', role: 'TENANT_ADMIN' }])
  })

  test('a username that is taken is refused with its reason, and the dialog keeps what was typed', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'Invite a user')
    await bodyGet('#invite-username').setValue('00123')
    await submitInvitation()
    expect(bodyGet('[data-testid="invite-form"] [role="alert"]').text()).toBe(en('refused.invitation'))
    expect(bodyGet<HTMLInputElement>('#invite-username').element.value).toBe('00123')

    inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
    await settle()
    await click(wrapper, 'Invite a user')
    expect(bodyGet<HTMLInputElement>('#invite-username').element.value).toBe('')
  })

  test('an invitation puts the user into the chosen groups, but offers none that the directory manages', async () => {
    const page = await adminAt('/admin/users')
    const group = (id: string, name: string, managed = false) => ({ id, name, description: null, members: 0, managed })
    page.answer('listGroups', [group('g1', 'Sales'), group('g2', 'Support'), group('g3', 'From Entra ID', true)])
    page.answer('inviteUser', refused(404), { id: ID })
    page.answer('getUser', cardWith({ status: 'INVITED' }))
    const wrapper = await start(page)

    await click(wrapper, 'Invite a user')
    expect(inBody('.invite-groups__item').map((it) => it.textContent?.trim())).toEqual(['Sales', 'Support'])
    await bodyGet('#invite-email').setValue('carol@acme.test')
    await bodyGet('[name="invite-groups"][value="g2"]').setValue(true)
    await bodyGet('[data-testid="invite-form"]').trigger('submit')
    await settle()
    expect(page.called('inviteUser')[0]?.args).toEqual([{ email: 'carol@acme.test', role: 'USER', groupIds: ['g2'] }])
    expect(dialog()?.textContent).toContain(en('refused.inviteGroup'))

    await bodyGet('[data-testid="invite-form"]').trigger('submit')
    await settle()
    expect(page.router.currentRoute.value.fullPath).toBe(`/admin/users/${ID}`)
  })

  test('an invitation without the feature for groups does not offer them', async () => {
    const page = await adminAt('/admin/users', { ...FREE, features: ['CONSOLE_USERS'] })
    page.answer('listGroups', [{ id: 'g1', name: 'Sales', description: null, members: 0, managed: false }])
    const wrapper = await start(page)
    await click(wrapper, 'Invite a user')
    expect(inBody('.invite-groups')).toHaveLength(0)
  })

  test('an invitation that is refused names why, and the dialog keeps the address', async () => {
    const page = await adminAt('/admin/users')
    page.answer('inviteUser', refused(422))
    const wrapper = await start(page)
    await openInvitation(wrapper, 'alice@acme.test')
    expect(bodyGet('[data-testid="invite-form"] [role="alert"]').text()).toBe(en('refused.invitation'))
    expect(bodyGet<HTMLInputElement>('#invite-email').element.value).toBe('alice@acme.test')
    expect(page.router.currentRoute.value.name).toBe('users')
  })

  test('the invitation dialog closes without inviting', async () => {
    const page = await adminAt('/admin/users')
    const wrapper = await start(page)
    await click(wrapper, 'Invite a user')
    expect(dialog()?.textContent).toContain(en('users.inviteDescription'))
    inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
    await settle()
    expect(dialog()).toBeNull()
    expect(page.called('inviteUser')).toHaveLength(0)
  })

  test('everyone is signed out only after a confirmation in the danger zone, the admin too', async () => {
    const page = await adminAt('/admin/users')
    page.answer('endAllSessions', undefined)
    page.answer('logout', undefined)
    const wrapper = await start(page)
    expect(wrapper.text()).toContain('Danger zone')

    await click(wrapper, 'Sign everyone out')
    expect(dialog()?.textContent).toContain(en('users.endAllConsequence'))
    await clickInBody('Cancel')
    expect(page.called('endAllSessions')).toHaveLength(0)

    await click(wrapper, 'Sign everyone out')
    await clickInBody('Sign everyone out now')
    expect(page.called('endAllSessions')).toHaveLength(1)
    expect(page.called('logout')).toHaveLength(1)
    expect(page.router.currentRoute.value.name).toBe('signed-out')
  })

  test('a failure to sign everyone out is shown in the confirmation, and signs nobody out', async () => {
    const page = await adminAt('/admin/users')
    page.answer('endAllSessions', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, 'Sign everyone out')
    await clickInBody('Sign everyone out now')
    expect(dialog()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(freshLoginTo('/admin/users#danger'))
    expect(page.called('logout')).toHaveLength(0)
    expect(page.router.currentRoute.value.name).toBe('users')
  })

  test('are shown in the language of the page', async () => {
    const page = await consoleAt('/admin/users', { languages: ['ru'] })
    page.answer('getSessions', { ...sessionsOf(), role: 'TENANT_ADMIN' })
    page.answer('getFactors', factorsWith())
    page.answer('getEntitlements', HUB)
    const wrapper = await start(page)
    expect(wrapper.get('h1').text()).toBe('Пользователи')
    expect(wrapper.text()).toContain('Почта или логин')
    expect(wrapper.text()).toContain('Опасная зона')
    expect(hasButton(wrapper, 'Пригласить пользователя')).toBe(true)
    expect(wrapper.get('[data-testid="user-count"]').text()).toContain('12, без ограничений')
  })
})

describe('the card of a user', () => {
  test('gives and takes a service and a group, but leaves alone what comes through a group or from the directory', async () => {
    const wiki = { id: 's1', entityId: 'https://wiki.example', name: 'Wiki', direct: true, groups: [], needsEmail: false }
    const mail = { id: 's2', entityId: 'https://mail.example', name: 'Mail', direct: false, groups: ['Entra'], needsEmail: false }
    const managed = { id: 'g2', name: 'Entra' }
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer(
      'getUser',
      cardWith({ serviceProviders: [mail], groups: [managed] }),
      cardWith({ serviceProviders: [mail, wiki], groups: [managed] }),
      cardWith({ serviceProviders: [mail], groups: [managed] }),
      cardWith({ serviceProviders: [mail], groups: [managed, { id: 'g1', name: 'Sales' }] }),
    )
    page.answer('listServiceProviders', [{ ...wiki, product: true, enabled: true }, { ...mail, product: false, enabled: true }])
    page.answer('listGroups', [
      { id: 'g1', name: 'Sales', description: null, members: 0, managed: false },
      { ...managed, description: null, members: 1, managed: true },
    ])
    for (const operation of ['assignUsers', 'unassignUsers', 'addGroupMembers', 'removeGroupMembers'] as const) page.answer(operation, undefined)
    const wrapper = await start(page)
    const takeAway = (name: string) => wrapper.find(`[aria-label="${en('group.unlinkNamed', { name })}"]`)
    expect(takeAway('Mail').exists()).toBe(false)
    expect(takeAway('Entra').exists()).toBe(false)
    expect(wrapper.findAll('#service-pick option').map((it) => it.text())).toEqual(['', 'Wiki'])
    expect(wrapper.findAll('#group-pick option').map((it) => it.text())).toEqual(['', 'Sales'])

    await wrapper.get('#service-pick').setValue('s1')
    await submit(wrapper, 'service-form')
    expect(page.called('assignUsers')[0]?.args).toEqual(['s1', [ID]])
    await takeAway('Wiki').trigger('click')
    await settle()
    expect(page.called('unassignUsers')[0]?.args).toEqual(['s1', [ID]])
    expect(takeAway('Wiki').exists()).toBe(false)

    await wrapper.get('#group-pick').setValue('g1')
    await submit(wrapper, 'group-form')
    expect(page.called('addGroupMembers')[0]?.args).toEqual(['g1', [ID]])
    await takeAway('Sales').trigger('click')
    await settle()
    expect(page.called('removeGroupMembers')[0]?.args).toEqual(['g1', [ID]])
  })

  test('shows who they are, their services and the newest events', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer(
      'getUser',
      cardWith({
        name: 'Carol',
        serviceProviders: [
          { id: 'sp', entityId: 'https://sp.example/saml', name: 'Wiki', direct: true, groups: [], needsEmail: false },
          { id: 'sp2', entityId: 'https://mail.example/saml', name: 'Mail', direct: false, groups: ['Board', 'Sales'], needsEmail: true },
          { id: 'sp3', entityId: 'https://hr.example/saml', name: 'HR', direct: true, groups: ['Sales'], needsEmail: false },
        ],
        groups: [
          { id: 'g1', name: 'Board' },
          { id: 'g2', name: 'Sales' },
        ],
        events: [
          { id: 'e2', occurredAt: '2026-11-03T09:00:00Z', action: 'user.blocked', actorType: 'USER', actorId: 'someone', actorName: 'admin@acme.test' },
          { id: 'e1', occurredAt: '2026-11-03T08:00:00Z', action: 'login.succeeded', actorType: 'USER', actorId: ID, actorName: null },
          { id: 'e0', occurredAt: '2026-11-02T08:00:00Z', action: 'user.created', actorType: 'SYSTEM', actorId: null, actorName: null },
        ],
      }),
    )
    const wrapper = await start(page)
    expect(page.called('getUser')[0]?.args).toEqual([ID])
    expect(wrapper.get('[data-testid="user-login"]').text()).toBe('carol@acme.test')
    expect(wrapper.get('h1').text()).toBe('carol@acme.test')
    expect(wrapper.text()).toContain('Carol')
    expect(wrapper.findAll('[data-testid="way-in"]').map((it) => it.text())).toEqual([
      'Assigned directly',
      'Through Board, Sales',
      'Assigned directly and through Sales',
    ])
    expect(wrapper.findAll('[data-testid="group-of-user"] a').map((it) => it.attributes('href'))).toEqual([
      '/console/admin/groups/g1',
      '/console/admin/groups/g2',
    ])
    expect(wrapper.get('[data-testid="user-role"]').text()).toBe('User')
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Active')
    expect(wrapper.get('[data-testid="service-provider"]').text()).toContain('Wiki')
    expect(wrapper.get('[data-testid="service-provider"] a').attributes('href')).toBe('/console/admin/service-providers/sp')
    expect(wrapper.get('[data-testid="user-journal"]').attributes('href')).toBe(
      `/console/admin/audit?person=${ID}`,
    )
    const events = wrapper.findAll('[data-testid="user-event"]').map((it) => it.text())
    expect(events[0]).toContain('User blocked, by admin@acme.test')
    expect(events[1]).toContain('Signed in, by the user')
    expect(events[1]).not.toContain(ID)
    expect(events[2]).toContain('User created, by the system')
    expect(hasButton(wrapper, 'Send the invitation again')).toBe(false)
    expect(wrapper.findAll('section h2').map((it) => it.text())).toEqual([
      'Profile',
      'Username',
      'Role',
      'Sessions',
      'Lost factors',
      'Services',
      'Groups',
      'Recent events',
      'Danger zone',
    ])
  })

  test('without a name, services or events says so', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith())
    const wrapper = await start(page)
    expect(wrapper.text()).toContain('Not given')
    expect(wrapper.get('[data-testid="no-service-providers"]').text()).toBe(en('user.noServices'))
    expect(wrapper.text()).toContain(en('user.noEvents'))
  })

  test('of a user the directory manages says so, and does not offer to unblock whom the directory blocked', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith({ status: 'BLOCKED', directory: 'INACTIVE' }))
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="managed-badge"]').text()).toBe(en('directory.badge'))
    expect(wrapper.text()).toContain(en('user.managed'))
    expect(wrapper.get('[data-testid="directory-blocks"]').text()).toBe(en('user.directoryBlocks'))
    expect(hasButton(wrapper, en('user.unblock'))).toBe(false)
    expect(hasButton(wrapper, en('user.erase'))).toBe(true)
  })

  test('of a managed user whom an admin blocked offers to unblock them', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith({ status: 'BLOCKED', directory: 'ACTIVE' }))
    expect(hasButton(await start(page), en('user.unblock'))).toBe(true)
  })

  test('shows markup in a name or the name of a service as text', async () => {
    const markup = '<img src=x onerror="window.hit=1">'
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer(
      'getUser',
      cardWith({ name: markup, serviceProviders: [{ id: 'sp', entityId: 'https://sp.example/saml', name: `<b>Wiki</b>${markup}`, direct: true, groups: [], needsEmail: false }] }),
    )
    const wrapper = await start(page)
    expect(wrapper.text()).toContain(markup)
    expect(wrapper.get('[data-testid="service-provider"]').text()).toContain(`<b>Wiki</b>${markup}`)
    expect(wrapper.find('img').exists()).toBe(false)
    expect(wrapper.find('b').exists()).toBe(false)
  })

  test('of a user who is gone says so', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', refused(404))
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="no-such-user"]').text()).toContain('no such user')
    expect(wrapper.find('[data-testid="user-login"]').exists()).toBe(false)
  })

  test('blocks an active user after a confirmation, unblocks a blocked one, and reads the card anew after each', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith(), cardWith({ status: 'BLOCKED' }), cardWith())
    page.answer('blockUser', undefined)
    page.answer('unblockUser', undefined)
    const wrapper = await start(page)

    expect(hasButton(wrapper, 'Unblock')).toBe(false)
    await click(wrapper, 'Block')
    expect(dialog()?.textContent).toContain('Block carol@acme.test?')
    await clickInBody('Cancel')
    expect(page.called('blockUser')).toHaveLength(0)

    await click(wrapper, 'Block')
    await clickInBody('Block user')
    expect(page.called('blockUser')[0]?.args).toEqual([ID])
    expect(dialog()).toBeNull()
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Blocked')
    expect(notice(wrapper)).toContain('blocked, and their sessions are ended')
    expect(hasButton(wrapper, 'Block')).toBe(false)

    await click(wrapper, 'Unblock')
    expect(page.called('unblockUser')[0]?.args).toEqual([ID])
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Active')
  })

  test('a refused block is shown in the confirmation, which stays open', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith())
    page.answer('blockUser', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'Block')
    await clickInBody('Block user')
    expect(dialog()?.querySelector('[role="alert"]')?.textContent?.trim()).toBe(en('refused.block'))
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('Active')
  })

  test('an invited user can be neither blocked nor unblocked, only erased', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith({ status: 'INVITED' }))
    const wrapper = await start(page)
    expect(hasButton(wrapper, 'Block')).toBe(false)
    expect(hasButton(wrapper, 'Unblock')).toBe(false)
    expect(hasButton(wrapper, 'Erase user')).toBe(true)
  })

  test('makes a user an admin, and the last admin is not made a user', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith(), cardWith({ role: 'TENANT_ADMIN' }))
    page.answer('changeRole', undefined, refused(422))
    const wrapper = await start(page)
    expect(wrapper.find('[data-testid="hub-action"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="demotion-note"]').exists()).toBe(false)

    await click(wrapper, 'Make admin')
    expect(page.called('changeRole')[0]?.args).toEqual([ID, 'TENANT_ADMIN'])
    expect(wrapper.get('[data-testid="user-role"]').text()).toBe('Admin')
    expect(notice(wrapper)).toBe(en('notice.roleChanged'))

    await click(wrapper, 'Take the admin role away')
    expect(page.called('changeRole')[1]?.args).toEqual([ID, 'USER'])
    expect(wrapper.get('[data-testid="role-form"] [role="alert"]').text()).toBe(en('refused.lastAdmin'))
    expect(wrapper.get('[data-testid="user-role"]').text()).toBe('Admin')
  })

  test('a user without an email is not offered the admin role or another mail, which need one', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith({ status: 'INVITED', email: null, username: '00123' }))
    const wrapper = await start(page)

    expect(hasButton(wrapper, 'Make admin')).toBe(false)
    expect(wrapper.get('[data-testid="admin-needs-email"]').text()).toBe(en('user.adminNeedsEmail'))
    expect(hasButton(wrapper, 'Send the invitation again')).toBe(false)
  })

  describe('and an email that was added later', () => {
    const added = (overrides: Partial<UserCard> = {}) => cardWith({ username: '00123', emailAdded: true, ...overrides })

    /** The button that opens the question has the same name. */
    async function removeEmail(wrapper: VueWrapper) {
      await click(wrapper, 'Remove email')
      const confirm = inBody<HTMLButtonElement>('[role="alertdialog"] button').find((it) => it.textContent?.trim() === 'Remove email')
      if (confirm === undefined) throw new Error(`The question has no such button: ${dialog()?.textContent}`)
      confirm.click()
      await settle()
    }

    test.each([
      ['ACTIVE', 'notice.emailRemoved', true],
      ['BLOCKED', 'notice.emailRemovedBlocked', false],
    ] as const)('of a user %s is removed after a question, and the page says how they come back', async (status, told, offersCode) => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', added({ status }), added({ status, email: null, emailAdded: false }))
      page.answer('removeUserEmail', undefined)
      const wrapper = await start(page)
      await click(wrapper, 'Remove email')
      expect(dialog()?.textContent).toContain('Remove carol@acme.test from the account?')
      expect(dialog()?.textContent).toContain('00123')
      await clickInBody('Cancel')
      expect(page.called('removeUserEmail')).toHaveLength(0)

      await removeEmail(wrapper)
      expect(page.called('removeUserEmail').map((it) => it.args)).toEqual([[ID]])
      expect(notice(wrapper)).toBe(en(told))
      expect(dialog()).toBeNull()
      expect(wrapper.find('#email').exists()).toBe(false)
      expect(wrapper.find('#access-link').exists()).toBe(offersCode)
      expect(wrapper.get('h1').element.contains(document.activeElement)).toBe(true)
    })

    test('is not spoken of when the account began with its email', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ username: '00123' }))
      expect((await start(page)).find('#email').exists()).toBe(false)
    })

    test.each([
      ['is the only login', { username: null }, 'user.emailOnly'],
      ['belongs to an admin', { role: 'TENANT_ADMIN' }, 'user.emailOfAdmin'],
      ['comes from a directory', { directory: 'ACTIVE' }, 'user.emailManaged'],
    ] as const)('stays when it %s, and the page says what to do first', async (_, overrides, told) => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', added(overrides))
      const wrapper = await start(page)
      expect(wrapper.get('[data-testid="email-stays"]').text()).toBe(en(told))
      expect(hasButton(wrapper, 'Remove email')).toBe(false)
    })

    test.each([
      ['the user changed meanwhile', refused(422), en('refused.removeEmail')],
      ['a directory took the user over', refused(409), en('user.emailManaged')],
    ])('is not removed when %s, and the question says why', async (_, failure, told) => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', added())
      page.answer('removeUserEmail', failure)
      const wrapper = await start(page)
      await removeEmail(wrapper)
      expect(inBody('[role="alertdialog"] [role="alert"]').map((it) => it.textContent?.trim())).toEqual([told])
      expect(wrapper.find('[data-testid="admin-notice"]').exists()).toBe(false)
    })

    test('needs a fresh login, which leads back to the section', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', added())
      page.answer('removeUserEmail', refused(403, 'reauthentication_required'))
      const wrapper = await start(page)
      await removeEmail(wrapper)
      expect(dialog()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(freshLoginTo(`/admin/users/${ID}#email`))
    })
  })

  describe('and the username', () => {
    const typed = (wrapper: VueWrapper) => (wrapper.get('#user-username').element as HTMLInputElement).value
    const problem = (wrapper: VueWrapper) => wrapper.get('[data-testid="username-form"] [role="alert"]').text()

    /** The button that opens the question has the same name. */
    async function confirmRemoval() {
      const confirm = inBody<HTMLButtonElement>('[role="alertdialog"] button').find((it) => it.textContent?.trim() === 'Remove username')
      if (confirm === undefined) throw new Error(`The question has no such button: ${dialog()?.textContent}`)
      confirm.click()
      await settle()
    }

    test('is shown beside the email, or as not given', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ username: 'carol.7' }))
      const wrapper = await start(page)
      expect(wrapper.get('[data-testid="profile-email"]').text()).toBe('carol@acme.test')
      expect(wrapper.get('[data-testid="profile-username"]').text()).toBe('carol.7')
      wrapper.unmount()

      const other = await adminAt(`/admin/users/${ID}`)
      other.answer('getUser', cardWith({ email: null, username: '00123' }))
      expect((await start(other)).get('[data-testid="profile-email"]').text()).toBe(en('user.notGiven'))
    })

    test('is added, changed and removed, and the card is read anew after each', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith(), cardWith({ username: '00123' }), cardWith({ username: '00124' }), cardWith())
      page.answer('changeUsername', undefined)
      const wrapper = await start(page)
      expect(hasButton(wrapper, 'Remove username')).toBe(false)

      await wrapper.get('#user-username').setValue(' 00123 ')
      expect(hasButton(wrapper, 'Add username')).toBe(true)
      await submit(wrapper, 'username-form')
      expect(notice(wrapper)).toBe(en('notice.usernameSaved'))
      expect(typed(wrapper)).toBe('00123')

      await wrapper.get('#user-username').setValue('00124')
      expect(hasButton(wrapper, 'Change username')).toBe(true)
      await submit(wrapper, 'username-form')
      expect(wrapper.get('[data-testid="profile-username"]').text()).toBe('00124')

      await click(wrapper, 'Remove username')
      expect(dialog()?.textContent).toContain('Remove the username 00124?')
      expect(dialog()?.textContent).toContain('carol@acme.test')
      await clickInBody('Cancel')
      expect(page.called('changeUsername')).toHaveLength(2)

      await click(wrapper, 'Remove username')
      await confirmRemoval()
      expect(page.called('changeUsername').map((it) => it.args)).toEqual([[ID, '00123'], [ID, '00124'], [ID, null]])
      expect(notice(wrapper)).toBe(en('notice.usernameRemoved'))
      expect(typed(wrapper)).toBe('')
      expect(dialog()).toBeNull()
    })

    test.each([
      ['INVITED', '2026-11-06T09:00:00Z', 'notice.usernameSavedLinkOut'],
      ['ACTIVE', '2026-11-06T09:00:00Z', 'notice.usernameSavedLinkOut'],
      ['INVITED', null, 'notice.usernameSaved'],
    ] as const)('of a user %s with a QR code until %s is changed, and the page tells when the code still names the old one', async (status, linkUntil, told) => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ email: null, username: '00132', status, linkUntil }))
      page.answer('changeUsername', undefined)
      const wrapper = await start(page)
      await wrapper.get('#user-username').setValue('00123')
      await submit(wrapper, 'username-form')
      expect(notice(wrapper)).toBe(en(told))
    })

    test('that is the only login can be changed but not removed', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ email: null, username: '00123' }))
      const wrapper = await start(page)
      expect(wrapper.get('#username').text()).toContain(en('user.usernameOnly'))
      expect(hasButton(wrapper, 'Change username')).toBe(true)
      expect(hasButton(wrapper, 'Remove username')).toBe(false)
    })

    test('that is taken or not valid is refused with its reason, and stays typed', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ username: '00123' }))
      page.answer('changeUsername', refused(422))
      const wrapper = await start(page)
      await wrapper.get('#user-username').setValue('00777')
      await submit(wrapper, 'username-form')
      expect(problem(wrapper)).toBe(en('refused.username'))
      expect(typed(wrapper)).toBe('00777')
      expect(wrapper.find('[data-testid="admin-notice"]').exists()).toBe(false)
    })

    test('that is too long is sent whole, as a cut one would be the login of nobody, and the page names the limit', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith())
      page.answer('changeUsername', refused(422))
      const wrapper = await start(page)
      expect(wrapper.get('#user-username').attributes('maxlength')).toBeUndefined()
      await wrapper.get('#user-username').setValue('1'.repeat(65))
      await submit(wrapper, 'username-form')
      expect(page.called('changeUsername').map((it) => it.args)).toEqual([[ID, '1'.repeat(65)]])
      expect(problem(wrapper)).toBe(en('refused.username'))
      expect(wrapper.get('[data-testid="username-form"]').text()).toContain('up to 64 letters')
    })

    test.each([
      ['the email went', refused(422), en('refused.onlyLogin')],
      ['a directory took the user over', refused(409), en('user.usernameManaged')],
    ])('is not removed when %s meanwhile', async (_, failure, told) => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ username: '00123' }))
      page.answer('changeUsername', failure)
      const wrapper = await start(page)
      await click(wrapper, 'Remove username')
      await confirmRemoval()
      expect(inBody('[role="alertdialog"] [role="alert"]').map((it) => it.textContent?.trim())).toEqual([told])
    })

    test('needs a fresh login, which leads back to the section', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith())
      page.answer('changeUsername', refused(403, 'reauthentication_required'))
      const wrapper = await start(page)
      await wrapper.get('#user-username').setValue('00123')
      await submit(wrapper, 'username-form')
      expect(wrapper.get('[data-testid="username-form"] [role="alert"] a').attributes('href')).toBe(freshLoginTo(`/admin/users/${ID}#username`))
    })

    test('needs a fresh login to be removed too, and the question stays open with the link to it', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ username: '00123' }))
      page.answer('changeUsername', refused(403, 'reauthentication_required'))
      const wrapper = await start(page)
      await click(wrapper, 'Remove username')
      await confirmRemoval()
      expect(dialog()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(freshLoginTo(`/admin/users/${ID}#username`))
    })

    test('of a managed user is left alone, and a directory that took over meanwhile is named', async () => {
      const page = await adminAt(`/admin/users/${ID}`)
      page.answer('getUser', cardWith({ directory: 'ACTIVE' }))
      const managed = await start(page)
      expect(managed.get('[data-testid="username-managed"]').text()).toBe(en('user.usernameManaged'))
      expect(managed.find('[data-testid="username-form"]').exists()).toBe(false)
      managed.unmount()

      const later = await adminAt(`/admin/users/${ID}`)
      later.answer('getUser', cardWith())
      later.answer('changeUsername', refused(409))
      const wrapper = await start(later)
      await wrapper.get('#user-username').setValue('00123')
      await submit(wrapper, 'username-form')
      expect(problem(wrapper)).toBe(en('user.usernameManaged'))
    })

    test('is a Hub action on a plan without it', async () => {
      const page = await adminAt(`/admin/users/${ID}`, FREE)
      page.answer('getUser', cardWith())
      const wrapper = await start(page)
      expect(wrapper.find('[data-testid="username-form"]').exists()).toBe(false)
      expect(wrapper.get('#username [data-testid="hub-action"]').text()).toContain('Add username')
    })
  })

  test('marks the services that refuse a user without an email', async () => {
    const service = (id: string, name: string, needsEmail: boolean) => ({ id, entityId: `https://${id}.example`, name, direct: true, groups: [], needsEmail })
    const serviceProviders = [service('s1', 'Wiki', false), service('s2', 'Mail', true)]
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith({ email: null, username: '00123', serviceProviders }))
    const wrapper = await start(page)
    const marks = wrapper.findAll('[data-testid="service-provider"]').map((it) => it.find('[data-testid="lacks-email"]').exists())
    expect(marks).toEqual([false, true])
    expect(wrapper.get('[data-testid="services-need-email"]').text()).toBe(en('user.servicesNeedEmail'))
    wrapper.unmount()

    const other = await adminAt(`/admin/users/${ID}`)
    other.answer('getUser', cardWith({ serviceProviders }))
    const reachable = await start(other)
    expect(reachable.find('[data-testid="lacks-email"]').exists()).toBe(false)
    expect(reachable.find('[data-testid="services-need-email"]').exists()).toBe(false)
  })

  test('an invitation is sent again only to a user who has not accepted one', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith({ status: 'INVITED' }))
    page.answer('resendInvitation', undefined, refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'Send the invitation again')
    expect(page.called('resendInvitation')[0]?.args).toEqual([ID])
    expect(notice(wrapper)).toContain('A new invitation is on its way')

    await click(wrapper, 'Send the invitation again')
    expect(wrapper.get('[role="alert"]').text()).toBe(en('refused.alreadyAccepted'))
  })

  test('the sessions of the user end', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith())
    page.answer('endUserSessions', undefined)
    const wrapper = await start(page)
    await click(wrapper, 'End their sessions')
    expect(page.called('endUserSessions')[0]?.args).toEqual([ID])
    expect(notice(wrapper)).toBe('Their sessions are ended.')
  })

  test('MFA is reset only after a confirmation, and an old login leads to a fresh one', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith())
    page.answer('resetMfa', refused(403, 'reauthentication_required'), undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Reset MFA')
    expect(dialog()?.textContent).toContain('carol@acme.test')
    await clickInBody('Cancel')
    expect(page.called('resetMfa')).toHaveLength(0)

    await click(wrapper, 'Reset MFA')
    await clickInBody('Remove their factors')
    expect(dialog()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(freshLoginTo(`/admin/users/${ID}#factors`))

    await clickInBody('Remove their factors')
    expect(page.called('resetMfa').map((it) => it.args)).toEqual([[ID], [ID]])
    expect(dialog()).toBeNull()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(notice(wrapper)).toContain('set up new ones at their next sign-in')
  })

  test('erasing asks first in the danger zone, then leads back to the users with a notice', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith())
    page.answer('eraseUser', undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Erase user')
    expect(dialog()?.textContent).toContain('Erase carol@acme.test for good?')
    expect(dialog()?.textContent).toContain(en('user.eraseConsequence'))
    expect(dialog()?.textContent).not.toContain(en('user.eraseDescription'))
    await clickInBody('Cancel')
    expect(dialog()).toBeNull()
    expect(page.called('eraseUser')).toHaveLength(0)

    await click(wrapper, 'Erase user')
    await clickInBody('Erase for good')
    expect(page.called('eraseUser')[0]?.args).toEqual([ID])
    expect(page.router.currentRoute.value.name).toBe('users')
    expect(notice(wrapper)).toBe('carol@acme.test is erased.')
    expect(page.queries.getQueryCache().findAll({ queryKey: ['admin', 'users', ID] })).toEqual([])
  })

  test('the last admin is not erased, which the confirmation says', async () => {
    const page = await adminAt(`/admin/users/${ID}`)
    page.answer('getUser', cardWith({ role: 'TENANT_ADMIN' }))
    page.answer('eraseUser', refused(422))
    const wrapper = await start(page)
    await click(wrapper, 'Erase user')
    await clickInBody('Erase for good')
    expect(dialog()?.querySelector('[role="alert"]')?.textContent?.trim()).toBe(en('refused.lastAdmin'))
    expect(bodyButton('Erase for good')?.disabled).toBe(false)
    expect(page.router.currentRoute.value.name).toBe('user')
    expect(wrapper.get('[data-testid="user-login"]').text()).toBe('carol@acme.test')
  })

  test('is shown in the language of the page', async () => {
    const page = await consoleAt(`/admin/users/${ID}`, { languages: ['ja'] })
    page.answer('getSessions', { ...sessionsOf(), role: 'TENANT_ADMIN' })
    page.answer('getFactors', factorsWith())
    page.answer('getEntitlements', HUB)
    page.answer('getUser', cardWith({ status: 'BLOCKED' }))
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="user-status"]').text()).toBe('ブロック中')
    expect(wrapper.text()).toContain('危険な操作')
    expect(hasButton(wrapper, 'ブロックを解除')).toBe(true)
    expect(hasButton(wrapper, 'ユーザーを削除')).toBe(true)
  })
})

describe('the policy', () => {
  const field = (wrapper: VueWrapper, selector: string) => wrapper.get(selector).element as HTMLInputElement

  test('is shown in minutes and saved in seconds with the version it was read with, then with the next one', async () => {
    const page = await adminAt('/admin/policy')
    page.answer('getPolicy', policyOf('"3"'), policyOf('"4"', { sessionIdleSeconds: 900 }))
    page.answer('savePolicy', '"4"', '"5"')
    const wrapper = await start(page)
    expect(wrapper.text()).toContain('Admins always sign in with a second factor')
    expect(field(wrapper, 'input[name="mfa-for-users"]').checked).toBe(true)
    expect(field(wrapper, 'input[name="passkey-required"]').checked).toBe(false)
    expect(field(wrapper, '#idle-minutes').value).toBe('30')
    expect(field(wrapper, '#absolute-minutes').value).toBe('720')
    expect(wrapper.get('label[for="idle-minutes"]').text()).toBe('Idle timeout, minutes')
    expect(wrapper.get(`#${field(wrapper, '#idle-minutes').getAttribute('aria-describedby')}`).text()).toBe('From 5 to 60 minutes.')
    expect(wrapper.get(`#${field(wrapper, '#absolute-minutes').getAttribute('aria-describedby')}`).text()).toBe(
      'From the idle timeout to 1440 minutes.',
    )

    await wrapper.get('input[name="mfa-for-users"]').setValue(false)
    await wrapper.get('#idle-minutes').setValue('15')
    await submit(wrapper, 'policy-form')
    expect(page.called('savePolicy')[0]?.args).toEqual([
      { mfaForUsers: false, passkeyRequired: false, sessionIdleSeconds: 900, sessionAbsoluteSeconds: 43200 },
      '"3"',
    ])
    expect(wrapper.find('[data-testid="policy-saved"]').exists()).toBe(true)

    await submit(wrapper, 'policy-form')
    expect(page.called('savePolicy')[1]?.args[1]).toBe('"4"')
  })

  test('saved meanwhile by someone else offers to load their version, and the change is made again on top of it', async () => {
    const page = await adminAt('/admin/policy')
    page.answer('getPolicy', policyOf('"3"'), policyOf('"4"', { passkeyRequired: true, sessionIdleSeconds: 600 }))
    page.answer('savePolicy', refused(412), '"5"')
    const wrapper = await start(page)

    await wrapper.get('#absolute-minutes').setValue('600')
    await submit(wrapper, 'policy-form')
    expect(wrapper.get('[data-testid="policy-conflict"]').text()).toContain('Someone else saved the policy')
    expect(wrapper.find('[data-testid="policy-saved"]').exists()).toBe(false)
    expect(field(wrapper, '#absolute-minutes').value).toBe('600')

    await click(wrapper, 'Load the current policy')
    expect(wrapper.find('[data-testid="policy-conflict"]').exists()).toBe(false)
    expect(field(wrapper, 'input[name="passkey-required"]').checked).toBe(true)
    expect(field(wrapper, '#idle-minutes').value).toBe('10')
    expect(field(wrapper, '#absolute-minutes').value).toBe('720')

    await wrapper.get('#absolute-minutes').setValue('600')
    await submit(wrapper, 'policy-form')
    expect(page.called('savePolicy')[1]?.args).toEqual([
      { mfaForUsers: true, passkeyRequired: true, sessionIdleSeconds: 600, sessionAbsoluteSeconds: 36000 },
      '"4"',
    ])
    expect(wrapper.find('[data-testid="policy-saved"]').exists()).toBe(true)
  })

  test('timeouts out of bounds are refused with the bounds, and the form keeps them', async () => {
    const page = await adminAt('/admin/policy')
    page.answer('getPolicy', policyOf('"3"'))
    page.answer('savePolicy', refused(422))
    const wrapper = await start(page)
    await wrapper.get('#absolute-minutes').setValue('10')
    await submit(wrapper, 'policy-form')
    expect(wrapper.get('[role="alert"]').text()).toBe(timeoutsRefused(en))
    expect(field(wrapper, '#absolute-minutes').value).toBe('10')
  })

  test('an old login leads to a fresh one before the save', async () => {
    const page = await adminAt('/admin/policy')
    page.answer('getPolicy', policyOf('"3"'))
    page.answer('savePolicy', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await submit(wrapper, 'policy-form')
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo('/admin/policy'))
  })
})

describe('the policy in Japanese', () => {
  test('names the settings, the bounds and the actions in the language', async () => {
    const page = await consoleAt('/admin/policy', { languages: ['ja'] })
    page.answer('getSessions', { ...sessionsOf(), role: 'TENANT_ADMIN' })
    page.answer('getFactors', factorsWith())
    page.answer('getEntitlements', HUB)
    page.answer('getPolicy', policyOf('"3"'))
    const wrapper = await start(page)
    expect(wrapper.get('h1').text()).toBe('サインインポリシー')
    expect(wrapper.get('label[for="idle-minutes"]').text()).toBe('アイドルタイムアウト（分）')
    expect(wrapper.text()).toContain('5〜60 分。')
    expect(wrapper.text()).toContain('アイドルタイムアウトから 1440 分まで。')
    expect(hasButton(wrapper, 'ポリシーを保存')).toBe(true)
    expect(hasButton(wrapper, '既定値にリセット')).toBe(true)
  })
})
