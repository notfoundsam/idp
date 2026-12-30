import type { Entitlements } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { h } from 'vue'
import { alone, en, FREE, HUB, inBody, SCRIPT_URL, settle } from '../../testing'
import type { Explanation } from '../entitlements'
import HubAction from './HubAction.vue'
import HubBadge from './HubBadge.vue'
import HubExplanation from './HubExplanation.vue'
import ReadOnlySettings from './ReadOnlySettings.vue'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

async function show(component: Parameters<typeof alone>[0], entitlements: Entitlements | null, options: Parameters<typeof alone>[2] = {}) {
  const page = await alone(component, entitlements, options)
  mounted = page.wrapper
  return page
}

const dialog = () => document.querySelector<HTMLElement>('[role="dialog"]')
const explanation = () => document.querySelector('[data-testid="hub-explanation"]')
const sales = () => document.querySelector<HTMLAnchorElement>('[data-testid="sales-contact"]')

/** The explanation open, as a page shows it after a refusal. */
const explain = (reason: Explanation, entitlements: Entitlements | null) => show(HubExplanation, entitlements, { props: { reason, open: true } })

describe('the Hub badge', () => {
  test('names Hub in the hub color, or what the page gives it', async () => {
    const badge = await show(HubBadge, FREE)
    expect(badge.wrapper.text()).toBe('Hub')
    expect(badge.wrapper.classes()).toContain('badge--hub')
    expect(badge.wrapper.find('svg').attributes('aria-hidden')).toBe('true')
    mounted?.unmount()

    const labelled = await show(HubBadge, FREE, { slots: { default: () => 'In Hub' } })
    expect(labelled.wrapper.text()).toBe('In Hub')
  })
})

describe('a Hub action', () => {
  test('never calls the API, and opens what the feature does and that it is part of Hub', async () => {
    const page = await show(HubAction, FREE, { props: { label: 'Invite', reason: 'CONSOLE_USERS' } })
    const trigger = page.wrapper.get('button')
    expect(trigger.text()).toBe('Invite Hub')
    expect(trigger.find('[data-testid="hub-badge"]').exists()).toBe(true)
    expect(dialog()).toBeNull()

    await trigger.trigger('click')
    await settle()
    expect(page.calls).toEqual([])
    expect(dialog()?.querySelector('h2')?.textContent).toBe(en('hub.name.CONSOLE_USERS'))
    expect(explanation()?.textContent).toContain(en('hub.feature.CONSOLE_USERS'))
    expect(explanation()?.textContent).toContain(en('hub.partOf'))
    expect(document.querySelector('style')).toBeNull()
  })

  test('in place of an action at the user limit carries no Hub badge, since on HUB the limit is an override', async () => {
    const page = await show(HubAction, { ...HUB, limits: { MAX_USERS: 12 } }, { props: { label: 'Unblock', reason: 'user-limit' } })
    expect(page.wrapper.get('button').text()).toBe('Unblock')
    expect(page.wrapper.find('[data-testid="hub-badge"]').exists()).toBe(false)

    await page.wrapper.get('button').trigger('click')
    await settle()
    expect(page.calls).toEqual([])
    expect(explanation()?.textContent).toContain(en('hub.limit.HUB'))
  })
})

describe('the explanation', () => {
  test.each(['CONSOLE_USERS', 'CUSTOM_POLICY', 'CUSTOM_APPS'] as const)('of %s names the feature and Hub', async (feature) => {
    await explain(feature, FREE)
    expect(dialog()?.querySelector('h2')?.textContent).toBe(en(`hub.name.${feature}`))
    expect(explanation()?.textContent).toContain(en(`hub.feature.${feature}`))
    expect(explanation()?.querySelector('[data-testid="hub-badge"]')).not.toBeNull()
  })

  test('of the limit on FREE offers Hub, or blocking and erasing', async () => {
    await explain('user-limit', { ...FREE, usage: { MAX_USERS: 100 } })
    expect(dialog()?.querySelector('h2')?.textContent).toBe(en('hub.limitTitle'))
    expect(explanation()?.textContent?.trim()).toBe(en('hub.limit.FREE'))
    expect(en('hub.limit.FREE')).toContain('Hub')
    expect(explanation()?.querySelector('[data-testid="hub-badge"]')).toBeNull()
  })

  test('of the limit on HUB offers blocking and erasing, and not Hub, nor sales without a contact', async () => {
    await explain('user-limit', { ...HUB, limits: { MAX_USERS: 12 } })
    expect([...(explanation()?.querySelectorAll('p') ?? [])].map((it) => it.textContent)).toEqual([en('hub.limit.HUB')])
    expect(en('hub.limit.HUB')).not.toContain('Hub')
    expect(en('hub.limit.HUB')).not.toContain('sales')
    expect(sales()).toBeNull()
  })

  test('of the limit on HUB offers sales too when there is a contact', async () => {
    await explain('user-limit', { ...HUB, limits: { MAX_USERS: 12 }, salesContact: 'mailto:sales@idp.test' })
    expect([...(explanation()?.querySelectorAll('p') ?? [])].map((it) => it.textContent)).toEqual([en('hub.limit.HUB'), en('hub.raiseLimit')])
    expect(sales()?.getAttribute('href')).toBe('mailto:sales@idp.test')
  })

  test('of the limit on FREE offers Hub with a contact too, and never the raise of a limit', async () => {
    await explain('user-limit', { ...FREE, usage: { MAX_USERS: 100 }, salesContact: 'mailto:sales@idp.test' })
    expect(explanation()?.textContent?.trim()).toBe(en('hub.limit.FREE'))
    expect(sales()?.getAttribute('href')).toBe('mailto:sales@idp.test')
  })

  test('of the limit while the plan is unknown names the limit alone', async () => {
    await explain('user-limit', null)
    expect(explanation()?.textContent?.trim()).toBe(en('problem.usersFull'))
  })

  test('of a refusal for the plan says that the action is part of Hub', async () => {
    await explain('feature-required', FREE)
    expect(dialog()?.querySelector('h2')?.textContent).toBe(en('hub.available'))
    expect(explanation()?.textContent).toContain(en('hub.refused'))
  })

  test('in Japanese', async () => {
    const page = await alone(HubExplanation, FREE, { props: { reason: 'CUSTOM_POLICY', open: true } })
    mounted = page.wrapper
    page.i18n.locale.value = 'ja'
    await settle()
    expect(dialog()?.querySelector('h2')?.textContent).toBe('独自のサインインポリシー')
  })

  test.each([
    ['mailto:sales@idp.test', undefined],
    ['https://idp.example/sales', '_blank'],
  ])('links the sales contact %s apart from the page', async (contact, target) => {
    await explain('CONSOLE_USERS', { ...FREE, salesContact: contact })
    expect(sales()?.getAttribute('href')).toBe(contact)
    expect(sales()?.getAttribute('rel')).toBe('noopener noreferrer')
    expect(sales()?.getAttribute('target') ?? undefined).toBe(target)
    expect(sales()?.textContent?.trim()).toBe(en('hub.contactSales'))
    expect(sales()?.classList).toContain('button--primary')
  })

  test.each([null, SCRIPT_URL, 'http://idp.example/sales'])('links no sales contact for %s', async (contact) => {
    await explain('user-limit', { ...HUB, limits: { MAX_USERS: 12 }, salesContact: contact })
    expect(dialog()).not.toBeNull()
    expect(sales()).toBeNull()
    expect(explanation()?.textContent).not.toContain(en('hub.raiseLimit'))
  })

  test('closes, and tells its owner', async () => {
    const page = await explain('CUSTOM_APPS', FREE)
    inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
    await settle()
    expect(page.wrapper.emitted('update:open')).toEqual([[false]])
  })
})

describe('read-only settings', () => {
  const settings = [
    { label: 'NameID', value: 'Email address' },
    { label: 'Attributes', value: 'Email address, Display name' },
  ]

  test('show the values as text under a hub banner, and the free actions beside them', async () => {
    const page = await show(ReadOnlySettings, FREE, {
      props: { feature: 'CUSTOM_APPS', settings },
      slots: { default: () => h('button', { type: 'button' }, 'Remove service') },
    })
    const banner = page.wrapper.get('[data-testid="hub-banner"]')
    expect(banner.attributes('role')).toBe('status')
    expect(banner.classes()).toContain('banner--hub')
    expect(banner.text()).toContain(en('hub.feature.CUSTOM_APPS'))
    expect(banner.text()).toContain(en('hub.readOnly'))
    expect(page.wrapper.findAll('dt').map((it) => it.text())).toEqual(['NameID', 'Attributes'])
    expect(page.wrapper.findAll('dd').map((it) => it.text())).toEqual(['Email address', 'Email address, Display name'])
    expect(page.wrapper.findAll('input, select, textarea')).toHaveLength(0)
    expect(page.wrapper.get('button').text()).toBe('Remove service')
  })

  test('without free actions show no place for them', async () => {
    const page = await show(ReadOnlySettings, FREE, { props: { feature: 'CUSTOM_POLICY', settings } })
    expect(page.wrapper.get('[data-testid="hub-banner"]').text()).toContain(en('hub.feature.CUSTOM_POLICY'))
    expect(page.wrapper.find('.read-only__actions').exists()).toBe(false)
    expect(page.wrapper.findAll('button')).toHaveLength(0)
  })

  test('while the plan is unread show the values and the free actions without a hub banner', async () => {
    const page = await show(ReadOnlySettings, null, {
      props: { feature: null, settings },
      slots: { default: () => h('button', { type: 'button' }, 'Reset') },
    })
    expect(page.wrapper.find('[data-testid="hub-banner"]').exists()).toBe(false)
    expect(page.wrapper.findAll('dd').map((it) => it.text())).toEqual(['Email address', 'Email address, Display name'])
    expect(page.wrapper.get('button').text()).toBe('Reset')
  })
})
