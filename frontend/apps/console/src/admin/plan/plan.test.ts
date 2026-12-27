import type { Entitlements, Feature } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { adminAt, consoleAt, en, factorsWith, FREE, HUB, SCRIPT_URL, sessionsOf, settle } from '../../testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

async function planOf(entitlements: Entitlements, path = '/admin/plan') {
  const page = await adminAt(path, entitlements)
  mounted = await page.start()
  return { page, wrapper: mounted }
}

const features = (wrapper: VueWrapper) =>
  wrapper.findAll('[data-testid="plan-feature"]').map((it) => [
    it.attributes('data-feature'),
    it.find('[data-testid="plan-included"]').exists() ? 'included' : it.find('[data-testid="hub-badge"]').text(),
  ])

const users = (wrapper: VueWrapper) => wrapper.get('[data-testid="plan-users"]')

describe('the Plan page', () => {
  test('on FREE shows the plan, each implemented feature in Hub, and the limit', async () => {
    const { page, wrapper } = await planOf(FREE)
    expect(wrapper.get('h1').text()).toBe(en('plan.title'))
    expect(wrapper.get('[data-testid="plan-name"]').text()).toBe('Free')
    expect(features(wrapper)).toEqual([
      ['CONSOLE_USERS', 'In Hub'],
      ['CUSTOM_POLICY', 'In Hub'],
      ['CUSTOM_APPS', 'In Hub'],
      ['GROUPS', 'In Hub'],
      ['DIRECTORY_IMPORT', 'In Hub'],
      ['CUSTOM_SUBDOMAIN', 'In Hub'],
    ])
    expect(wrapper.text()).toContain(en('hub.feature.CUSTOM_POLICY'))
    expect(wrapper.text()).toContain(en('hub.name.CUSTOM_SUBDOMAIN'))
    expect(users(wrapper).text()).toContain('12 of 100')
    expect(users(wrapper).attributes('data-state')).toBe('normal')
    expect(wrapper.findAll('input, select, textarea, form')).toHaveLength(0)
    expect(page.calls.map((it) => it.operation).sort()).toEqual(['getEntitlements', 'getSessions'])
  })

  test('on HUB shows the implemented features included, and none of those not built yet', async () => {
    const { wrapper } = await planOf(HUB)
    expect(wrapper.get('[data-testid="plan-name"]').text()).toBe('Hub')
    expect(features(wrapper)).toEqual([
      ['CONSOLE_USERS', 'included'],
      ['CUSTOM_POLICY', 'included'],
      ['CUSTOM_APPS', 'included'],
      ['GROUPS', 'included'],
      ['DIRECTORY_IMPORT', 'included'],
      ['CUSTOM_SUBDOMAIN', 'included'],
    ])
    for (const hidden of ['OUTBOUND_SCIM']) expect(wrapper.html()).not.toContain(hidden)
  })

  test('shows a feature granted on top of FREE as included, and not one the console does not know', async () => {
    const { wrapper } = await planOf({ ...FREE, features: ['CUSTOM_APPS', 'CUSTOM_SUBDOMAIN', 'TELEPATHY' as Feature] })
    expect(features(wrapper)).toEqual([
      ['CONSOLE_USERS', 'In Hub'],
      ['CUSTOM_POLICY', 'In Hub'],
      ['CUSTOM_APPS', 'included'],
      ['GROUPS', 'In Hub'],
      ['DIRECTORY_IMPORT', 'In Hub'],
      ['CUSTOM_SUBDOMAIN', 'included'],
    ])
    expect(wrapper.html()).not.toContain('TELEPATHY')
  })

  test.each([
    [null, 12, '12, unlimited', 'normal', false],
    [100, 12, '12 of 100', 'normal', true],
    [100, 90, '90 of 100', 'warning', true],
    [100, 100, '100 of 100', 'danger', true],
    [1, 2, '2 of 1', 'danger', true],
  ])('with the limit %s and %s users shows %s', async (limit, used, text, state, bar) => {
    const { wrapper } = await planOf({ ...FREE, limits: { MAX_USERS: limit }, usage: { MAX_USERS: used } })
    expect(users(wrapper).text()).toBe(`${en('plan.users')}${text}`)
    expect(users(wrapper).attributes('data-state')).toBe(state)
    expect(users(wrapper).find('meter').exists()).toBe(bar)
    if (limit !== null) expect(users(wrapper).get('meter').attributes('value')).toBe(String(Math.min(used, limit)))
  })

  test.each([
    ['mailto:sales@idp.test', undefined],
    ['https://idp.example/sales', '_blank'],
  ])('links the sales contact %s', async (contact, target) => {
    const { wrapper } = await planOf({ ...FREE, salesContact: contact })
    const link = wrapper.get('[data-testid="sales-contact"]')
    expect(link.attributes('href')).toBe(contact)
    expect(link.attributes('rel')).toBe('noopener noreferrer')
    expect(link.attributes('target')).toBe(target)
    expect(wrapper.text()).toContain(en('plan.salesDescription.FREE'))
  })

  test('on HUB offers sales for a limit only, since the plan is Hub already', async () => {
    const { wrapper } = await planOf({ ...HUB, salesContact: 'mailto:sales@idp.test' })
    expect(wrapper.get('[data-testid="sales-contact"]').attributes('href')).toBe('mailto:sales@idp.test')
    expect(wrapper.text()).toContain(en('plan.salesDescription.HUB'))
    expect(wrapper.text()).not.toContain(en('plan.salesDescription.FREE'))
    expect(en('plan.salesDescription.HUB')).not.toContain('Hub')
  })

  test.each([null, SCRIPT_URL])('without a usable sales contact (%s) offers none', async (contact) => {
    const { wrapper } = await planOf({ ...HUB, salesContact: contact })
    expect(wrapper.find('[data-testid="sales-contact"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain(en('plan.sales'))
  })

  test('in Russian', async () => {
    const { page, wrapper } = await planOf(FREE)
    page.i18n.locale.value = 'ru'
    await settle()
    expect(wrapper.get('h1').text()).toBe('Тариф')
    expect(wrapper.get('[data-testid="plan-name"]').text()).toBe('Бесплатный')
    expect(users(wrapper).text()).toContain('12 из 100')
  })

  test('is for admins only', async () => {
    const page = await consoleAt('/admin/plan')
    page.answer('getSessions', sessionsOf())
    page.answer('getFactors', factorsWith())
    mounted = await page.start()
    expect(mounted.find('[data-testid="admins-only"]').exists()).toBe(true)
    expect(mounted.find('[data-testid="plan-feature"]').exists()).toBe(false)
    expect(page.called('getEntitlements')).toHaveLength(0)
  })
})

describe('the plan badge in the top bar', () => {
  test.each([
    [FREE, 'Free', 'badge--neutral'],
    [HUB, 'Hub', 'badge--hub'],
  ])('names the plan of an admin on every page and leads to the Plan page', async (entitlements, name, variant) => {
    const { page, wrapper } = await planOf(entitlements, '/sessions')
    const badge = wrapper.get('[data-testid="plan-badge"]')
    expect(badge.text()).toBe(name)
    expect(badge.attributes('aria-label')).toBe(`Plan: ${name}`)
    expect(badge.attributes('href')).toBe('/console/admin/plan')
    expect(badge.get('.badge').classes()).toContain(variant)

    await badge.trigger('click')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('plan')
    expect(wrapper.find('[data-testid="plan-feature"]').exists()).toBe(true)
    expect(page.called('getEntitlements')).toHaveLength(1)
  })

  test('is not shown to a user who is not an admin, whose page reads no plan', async () => {
    const page = await consoleAt('/sessions')
    page.answer('getSessions', sessionsOf())
    page.answer('getFactors', factorsWith())
    mounted = await page.start()
    expect(mounted.find('[data-testid="plan-badge"]').exists()).toBe(false)
    expect(page.called('getEntitlements')).toHaveLength(0)
  })

  test('is not shown while the plan cannot be read', async () => {
    const page = await adminAt('/sessions', new Error('offline') as unknown as Entitlements)
    mounted = await page.start()
    expect(mounted.find('[data-testid="plan-badge"]').exists()).toBe(false)
  })
})
