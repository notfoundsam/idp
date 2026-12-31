import type { Entitlements, Group, GroupSummary, VersionedGroup } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { adminAt, bodyGet, button, click, clickInBody, en, FREE, hasButton, HUB, refused, settle, submit, textsIn } from '../../testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const SALES = '3f1c9a52-6b0d-4e8a-9c47-1d2e5f8a7b36'
const WIKI = '0b9f7e3c-5a1d-4c2e-8f6b-2d4a9c1e7b30'
const MAIL = '7c2d1b80-4f3a-4e6d-8a95-6b0c9d8e7f12'
const CAROL = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'
const DAVE = '9a1e6c42-3f0b-4d8e-b7a5-1c2d3e4f5a60'

const summary = (overrides: Partial<GroupSummary> = {}): GroupSummary => ({ id: SALES, name: 'Sales', description: null, members: 0, managed: false, ...overrides })

const versioned = (version: string, overrides: Partial<Group> = {}): VersionedGroup => ({
  group: { id: SALES, name: 'Sales', description: 'Everyone who sells', members: 1, managed: false, serviceProviders: [], ...overrides },
  version,
})

const service = (id: string, name: string) => ({ id, name, entityId: `https://${name}.example/saml`, product: false, enabled: true })
const member = (id: string) => ({ id, email: `${id}@acme.test`, username: null, name: null, role: 'USER', status: 'ACTIVE' })
const notice = (wrapper: VueWrapper) => wrapper.get('[data-testid="admin-notice"]').text()
const has = (wrapper: VueWrapper, selector: string) => wrapper.find(selector).exists()
const linked = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="linked"] a').map((it) => it.text())
const hubActions = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="hub-action"]').map((it) => it.text())

async function start(page: Awaited<ReturnType<typeof adminAt>>) {
  mounted = await page.start()
  return mounted
}

describe('the list of groups', () => {
  async function list(groups: GroupSummary[], entitlements: Entitlements = HUB) {
    const page = await adminAt('/admin/groups', entitlements)
    page.answer('listGroups', groups)
    return page
  }

  test('names each group with its members and leads to its page', async () => {
    const wrapper = await start(await list([summary({ members: 1200, description: 'Everyone who sells' })]))
    const item = wrapper.get('[data-testid="group-item"]')
    expect(item.text()).toContain('Everyone who sells')
    expect(item.text()).toContain('1,200')
    expect(item.get('a').attributes('href')).toBe(`/console/admin/groups/${SALES}`)
  })

  test('shows a dash for a group without a description', async () => {
    const wrapper = await start(await list([summary()]))
    expect(wrapper.get('[data-testid="group-item"]').findAll('td')[1]?.text()).toBe('—')
  })

  test('says when there is none', async () => {
    const wrapper = await start(await list([]))
    expect(wrapper.get('[data-testid="no-groups"]').text()).toBe(en('groups.none'))
  })

  test('creates a group and opens it, or says that the name is taken', async () => {
    const page = await list([])
    page.answer('createGroup', refused(409), refused(422), SALES)
    page.answer('getGroup', versioned('"0"'))
    page.answer('listGroupMembers', { users: [], next: null })
    page.answer('listServiceProviders', [])
    const wrapper = await start(page)
    await click(wrapper, en('groups.create'))
    await bodyGet('#group-name').setValue('Sales')
    await bodyGet('#group-description').setValue('Everyone who sells')

    const send = async () => {
      await bodyGet('[data-testid="group-form"]').trigger('submit')
      await settle()
    }
    await send()
    expect(bodyGet('[role="dialog"] [role="alert"]').text()).toBe(en('refused.groupName'))
    await send()
    expect(bodyGet('[role="dialog"] [role="alert"]').text()).toBe(en('refused.group'))
    await send()
    expect(page.called('createGroup')[2]?.args).toEqual([{ name: 'Sales', description: 'Everyone who sells' }])
    expect(page.router.currentRoute.value.fullPath).toBe(`/admin/groups/${SALES}`)
    expect(notice(wrapper)).toBe(en('notice.groupCreated', { name: 'Sales' }))
  })

  test('on FREE still lists the groups, and explains instead of creating one', async () => {
    const wrapper = await start(await list([summary()], FREE))
    expect(wrapper.findAll('[data-testid="group-item"]')).toHaveLength(1)
    expect(hubActions(wrapper)).toEqual([`${en('groups.create')} Hub`])
  })
})

describe('the page of a group', () => {
  async function card({
    groups = [versioned('"0"')],
    members = [{ users: [], next: null }],
    entitlements = HUB,
  }: { groups?: unknown[]; members?: unknown[]; entitlements?: Entitlements } = {}) {
    const page = await adminAt(`/admin/groups/${SALES}`, entitlements)
    page.answer('getGroup', ...groups)
    page.answer('listGroupMembers', ...members)
    page.answer('listServiceProviders', [service(WIKI, 'Wiki'), service(MAIL, 'Mail')])
    return page
  }

  test('opens a service to the group, offers only the others, and takes one away', async () => {
    const wiki = { id: WIKI, name: 'Wiki', entityId: 'https://wiki.example/saml' }
    const page = await card({ groups: [versioned('"0"'), versioned('"0"', { serviceProviders: [wiki] }), versioned('"0"')] })
    page.answer('assignGroups', undefined)
    page.answer('unassignGroups', undefined)
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="no-links"]').text()).toBe(en('group.noServices'))

    await wrapper.get('#link-pick').setValue(WIKI)
    await submit(wrapper, 'link-form')
    expect(page.called('assignGroups')[0]?.args).toEqual([WIKI, [SALES]])
    expect(linked(wrapper)).toEqual(['Wiki'])
    expect(wrapper.findAll('#link-pick option').map((it) => it.text())).toEqual(['', 'Mail'])

    await wrapper.get(`[aria-label="${en('group.unlinkNamed', { name: 'Wiki' })}"]`).trigger('click')
    await settle()
    expect(page.called('unassignGroups')[0]?.args).toEqual([WIKI, [SALES]])
    expect(linked(wrapper)).toEqual([])
  })

  test('adds the selected users at once and takes the checked ones out', async () => {
    const page = await card({ members: [{ users: [], next: null }, { users: [member(CAROL)], next: null }, { users: [], next: null }] })
    page.answer('searchUsers', [member(CAROL)])
    page.answer('addGroupMembers', undefined)
    page.answer('removeGroupMembers', undefined)
    const wrapper = await start(page)
    expect(has(wrapper, '[data-testid="no-members"]')).toBe(true)

    await wrapper.get('#pick-login').setValue('carol@acme.test')
    await submit(wrapper, 'pick-form')
    await click(wrapper, en('group.addSelected'))
    expect(page.called('addGroupMembers')[0]?.args).toEqual([SALES, [CAROL]])
    expect(notice(wrapper)).toBe('1 user is in the group now.')

    await wrapper.get(`#revoke-${CAROL}`).setValue(true)
    await submit(wrapper, 'revoke-form')
    expect(page.called('removeGroupMembers')[0]?.args).toEqual([SALES, [CAROL]])
    expect(notice(wrapper)).toBe('1 user is out of the group now.')
    expect(has(wrapper, '[data-testid="no-members"]')).toBe(true)
  })

  test('a user gone meanwhile leaves the selection as it was', async () => {
    const page = await card()
    page.answer('searchUsers', [member(CAROL)])
    page.answer('addGroupMembers', refused(404))
    const wrapper = await start(page)
    await wrapper.get('#pick-login').setValue('carol@acme.test')
    await submit(wrapper, 'pick-form')
    await click(wrapper, en('group.addSelected'))
    expect(wrapper.get('[role="alert"]').text()).toBe(en('refused.userGone'))
    expect(wrapper.findAll('[data-testid="picked-user"]')).toHaveLength(1)
  })

  test('shows more members on request, after the last one shown', async () => {
    const page = await card({
      members: [
        { users: [member(CAROL)], next: CAROL },
        { users: [member(DAVE)], next: null },
      ],
    })
    const wrapper = await start(page)
    await click(wrapper, en('group.moreMembers'))
    expect(page.called('listGroupMembers').map((it) => it.args)).toEqual([
      [SALES, undefined],
      [SALES, CAROL],
    ])
    expect(wrapper.findAll('[data-testid="assigned-user"]')).toHaveLength(2)
    expect(hasButton(wrapper, en('group.moreMembers'))).toBe(false)
  })

  test('saves with the version read, and after a change of someone else loads theirs', async () => {
    const page = await card({ groups: [versioned('"0"'), versioned('"5"', { name: 'Selling' })] })
    page.answer('changeGroup', refused(412), '"6"')
    const wrapper = await start(page)
    const name = () => (wrapper.get('#group-name').element as HTMLInputElement).value
    await wrapper.get('#group-name').setValue('Trade')
    await submit(wrapper, 'group-details')
    expect(page.called('changeGroup')[0]?.args).toEqual([SALES, { name: 'Trade', description: 'Everyone who sells' }, '"0"'])
    expect(has(wrapper, '[data-testid="group-conflict"]')).toBe(true)

    await button(wrapper, en('group.loadCurrent')).trigger('click')
    await settle()
    expect(name()).toBe('Selling')
    await wrapper.get('#group-name').setValue('Trade')
    await submit(wrapper, 'group-details')
    expect(page.called('changeGroup')[1]?.args[2]).toBe('"5"')
    expect(has(wrapper, '[data-testid="group-saved"]')).toBe(true)
  })

  test('is deleted after a confirmation, which leads back to the list', async () => {
    const page = await card()
    page.answer('deleteGroup', undefined)
    page.answer('listGroups', [])
    const wrapper = await start(page)
    await click(wrapper, en('group.delete'))
    expect(page.called('deleteGroup')).toHaveLength(0)
    await clickInBody(en('group.deleteConfirm'))
    expect(page.called('deleteGroup')[0]?.args).toEqual([SALES])
    expect(page.router.currentRoute.value.fullPath).toBe('/admin/groups')
    expect(notice(wrapper)).toBe(en('notice.groupDeleted', { name: 'Sales' }))
  })

  test('on FREE takes access away and gives none', async () => {
    const wiki = { id: WIKI, name: 'Wiki', entityId: 'https://wiki.example/saml' }
    const page = await card({
      groups: [versioned('"0"', { serviceProviders: [wiki] })],
      members: [{ users: [member(CAROL)], next: null }],
      entitlements: FREE,
    })
    const wrapper = await start(page)
    expect(hubActions(wrapper)).toEqual([`${en('group.openService')} Hub`, `${en('group.add')} Hub`])
    for (const form of ['link-form', 'pick-form', 'group-details']) expect(has(wrapper, `[data-testid="${form}"]`)).toBe(false)
    expect(hasButton(wrapper, en('group.unlink'))).toBe(true)
    expect(has(wrapper, '[data-testid="revoke-form"]')).toBe(true)
    expect(hasButton(wrapper, en('group.delete'))).toBe(true)
  })

  test('of a group the directory manages shows its members and changes only its services', async () => {
    const page = await card({ groups: [versioned('"0"', { managed: true })], members: [{ users: [member(CAROL)], next: null }] })
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="managed-badge"]').text()).toBe(en('directory.badge'))
    expect(wrapper.text()).toContain(en('group.managedMembers'))
    expect(wrapper.findAll('[data-testid="assigned-user"]')).toHaveLength(1)
    expect(wrapper.findAll('input[type="checkbox"]')).toHaveLength(0)
    for (const form of ['pick-form', 'group-details']) expect(has(wrapper, `[data-testid="${form}"]`)).toBe(false)
    expect(hasButton(wrapper, en('group.delete'))).toBe(false)
    expect(has(wrapper, '[data-testid="link-form"]')).toBe(true)
  })

  test('of a group that is gone says so', async () => {
    const page = await card({ groups: [refused(404)], members: [refused(404)] })
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="no-such-group"]').text()).toBe(en('group.missing'))
  })
})

test.each(['ru', 'ja'] as const)('the groups speak %s', async (locale) => {
  const texts = textsIn(locale)
  for (const key of ['nav.groups', 'groups.create', 'group.openService', 'hub.feature.GROUPS'] as const) expect(texts(key)).not.toBe(en(key))
})
