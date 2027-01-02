import type { AuditEntry, Entitlements, Overview } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { adminAt, FREE, HUB, overviewWith, refused } from '../../testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

async function overviewOf(overview: Overview, entitlements: Entitlements = HUB) {
  const page = await adminAt('/', entitlements)
  page.answer('getOverview', overview)
  mounted = await page.start()
  return { page, wrapper: mounted }
}

const linksOf = (wrapper: VueWrapper, testId: string) =>
  wrapper.findAll(`[data-testid="${testId}"]`).map((it) => [it.text(), it.find('a').exists() ? it.get('a').attributes('href') : it.attributes('href')])

const NEW = overviewWith({ users: { INVITED: 0, ACTIVE: 1, BLOCKED: 0 }, activeAdmins: 1, groups: 0, serviceProviders: 0, accessGiven: false })

describe('the overview', () => {
  test('is the first page of an admin and says when nothing needs them', async () => {
    const { page, wrapper } = await overviewOf(overviewWith())
    expect(page.router.currentRoute.value.name).toBe('home')
    expect(wrapper.get('h1').text()).toBe('Overview')
    expect(wrapper.findAll('a[aria-current="page"]').map((it) => it.text())).toEqual(['Overview'])
    expect(wrapper.get('[data-testid="no-attention"]').text()).toBe('Nothing needs you now.')
    expect(wrapper.find('[data-testid="first-step"]').exists()).toBe(false)
    expect(page.called('getFactors')).toHaveLength(0)
  })

  test('counts the active users, the groups and the services, and leads to each list', async () => {
    const { wrapper } = await overviewOf(overviewWith({ users: { INVITED: 0, ACTIVE: 1200, BLOCKED: 5 } }))
    expect(linksOf(wrapper, 'overview-number')).toEqual([
      ['Active users1,200', '/console/admin/users?status=ACTIVE'],
      ['Groups3', '/console/admin/groups'],
      ['Services4', '/console/admin/service-providers'],
    ])
  })

  test('names what needs the admin, the most urgent first, with the page that settles it', async () => {
    const { wrapper } = await overviewOf(
      overviewWith({
        users: { INVITED: 2, ACTIVE: 12, BLOCKED: 0 },
        activeAdmins: 1,
        failingServices: [{ id: 'sp1', name: 'Wiki' }],
        expiringTokens: [
          { id: 't1', name: 'Okta', expiresAt: '2020-01-02T12:00:00Z' },
          { id: 't2', name: 'Entra', expiresAt: '2999-01-02T12:00:00Z' },
        ],
        rotationStarted: true,
      }),
    )
    expect(linksOf(wrapper, 'attention')).toEqual([
      ['The service Wiki does not take the accounts', '/console/admin/service-providers/sp1/provisioning'],
      ['The directory token Okta ended on Jan 2, 2020', '/console/admin/directory'],
      ['The directory token Entra ends on Jan 2, 2999', '/console/admin/directory'],
      ['A rotation of the signing keys was started and is not completed', '/console/admin/signing-keys'],
      ['The organisation has one admin. Make somebody else one too, so access is not lost', '/console/admin/users'],
      ['2 invitations are not accepted yet', '/console/admin/users?status=INVITED'],
    ])
    expect(wrapper.find('[data-testid="no-attention"]').exists()).toBe(false)
  })

  test.each([HUB, FREE])('tells who waits for a QR code apart from who was sent an invitation', async (plan) => {
    const { wrapper } = await overviewOf(overviewWith({ users: { INVITED: 3, ACTIVE: 12, BLOCKED: 0 }, awaitingLink: 2 }), plan)
    expect(linksOf(wrapper, 'attention')).toEqual([
      ['2 users without an email need a QR code to sign in', '/console/admin/users/links'],
      ['1 invitation is not accepted yet', '/console/admin/users?status=INVITED'],
    ])
  })

  test('counts nobody who waits for a QR code among the invitations', async () => {
    const { wrapper } = await overviewOf(overviewWith({ users: { INVITED: 1, ACTIVE: 12, BLOCKED: 0 }, awaitingLink: 1 }))
    expect(wrapper.findAll('[data-testid="attention"]').map((it) => it.text())).toEqual(['1 user without an email needs a QR code to sign in'])
  })

  test.each([
    [89, []],
    [90, ['The user limit is nearly reached: 90 of 100']],
    [100, ['The user limit is reached: 100 of 100']],
    [120, ['The user limit is reached: 120 of 100']],
  ])('of a limit of 100 users with %i taken warns: %j', async (used, expected) => {
    const { wrapper } = await overviewOf(overviewWith(), { ...FREE, usage: { MAX_USERS: used } })
    expect(wrapper.findAll('[data-testid="attention"]').map((it) => it.text())).toEqual(expected)
  })

  test('leads a new organisation through its first steps and does not ask it for a second admin yet', async () => {
    const { wrapper } = await overviewOf({ ...NEW, serviceProviders: 1 })
    const steps = wrapper.findAll('[data-testid="first-step"]')
    expect(steps.map((it) => it.attributes('data-done'))).toEqual(['true', 'false', 'false'])
    expect(steps[0]?.find('a').exists()).toBe(false)
    expect(steps[0]?.text()).toContain('Connect a service (done)')
    expect(steps.slice(1).map((it) => it.get('a').attributes('href'))).toEqual(['/console/admin/users', '/console/admin/users'])
    expect(wrapper.find('[data-testid="attention"]').exists()).toBe(false)
  })

  test('offers no step that the plan lacks, nor a second admin', async () => {
    const { wrapper } = await overviewOf(NEW, FREE)
    expect(wrapper.find('[data-testid="first-step"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="attention"]').exists()).toBe(false)
  })

  test('shows the last changes in words, by name, and leads to the audit log', async () => {
    const event: AuditEntry = {
      id: 'e1',
      occurredAt: '2026-11-04T09:00:00Z',
      action: 'sp.user_assigned',
      actorType: 'USER',
      actorId: 'u1',
      actorName: 'admin@acme.test',
      targetType: 'USER',
      targetId: 'u2',
      reference: null,
      ip: '192.0.2.10',
      details: { sp_id: 'sp1' },
    }
    const { wrapper } = await overviewOf(overviewWith({ events: [event], names: { u2: 'carol@acme.test', sp1: 'Wiki' } }))
    const cells = wrapper.get('[data-testid="overview-event"]').findAll('td')
    expect(cells.slice(1).map((it) => it.text())).toEqual(['Access to a service given: Wiki', 'admin@acme.test', 'carol@acme.test'])
    expect(wrapper.get('[data-testid="overview-journal"]').attributes('href')).toBe('/console/admin/audit')
  })

  test('that cannot be read says so and shows no numbers', async () => {
    const page = await adminAt('/')
    page.answer('getOverview', refused(503))
    mounted = await page.start()
    expect(mounted.find('[role="alert"]').exists()).toBe(true)
    expect(mounted.find('[data-testid="overview-number"]').exists()).toBe(false)
    expect(page.called('getOverview')).toHaveLength(1)
  })
})
