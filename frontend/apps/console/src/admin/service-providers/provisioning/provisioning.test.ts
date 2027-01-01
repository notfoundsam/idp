import type { Entitlements, Provisioning, ProvisioningState } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { adminAt, click, clickInBody, en, FREE, hasButton, HUB, refused, settle, submit, textsIn } from '../../../testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  vi.useRealTimers()
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const ID = '3f1c9a52-6b0d-4e8a-9c47-1d2e5f8a7b36'
const USER = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'
const URL = 'https://api.wiki.example/scim'

const PROVIDER = {
  serviceProvider: {
    id: ID,
    entityId: 'https://wiki.example/saml',
    name: 'Wiki',
    acs: [],
    authnRequestsSigned: false,
    signingCertificates: [],
    settings: { nameIdFormat: 'PERSISTENT' as const, signedPart: 'ASSERTION' as const, signatureAlgorithm: 'RSA_PSS_SHA256' as const, attributes: [] },
    product: false,
    enabled: true,
  },
  version: '"0"',
}

const stateOf = (overrides: Partial<ProvisioningState> = {}): Provisioning => ({
  address: 'ADMIN',
  connection: {
    url: URL,
    enabled: false,
    checkedAt: '2026-12-01T10:00:00Z',
    problem: null,
    problemSince: null,
    syncedAt: null,
    working: false,
    accounts: 0,
    problemCount: 0,
    problems: [],
    ...overrides,
  },
  people: 3,
})
const NONE: Provisioning = { address: 'ADMIN', connection: null, people: 3 }
const CHECKING = stateOf({ checkedAt: null })
const DONE = stateOf({ enabled: true, accounts: 3, syncedAt: '2026-12-01T10:05:00Z' })

async function open(states: Provisioning[], entitlements: Entitlements = HUB) {
  const page = await adminAt(`/admin/service-providers/${ID}/provisioning`, entitlements)
  page.answer('getServiceProvider', PROVIDER)
  page.answer('getProvisioning', ...states)
  mounted = await page.start()
  return { page, wrapper: mounted }
}

const text = (wrapper: VueWrapper, id: string) => wrapper.get(`[data-testid="${id}"]`).text()
const has = (wrapper: VueWrapper, id: string) => wrapper.find(`[data-testid="${id}"]`).exists()
const status = (wrapper: VueWrapper) => wrapper.get('[data-testid="provisioning-status"]').attributes('data-status')

async function fill(wrapper: VueWrapper, url: string, token: string) {
  await wrapper.get('input[name="scim-url"]').setValue(url)
  await wrapper.get('input[name="scim-token"]').setValue(token)
  await submit(wrapper, 'connection-form')
}

describe('the accounts in a service', () => {
  test('start with what the service will learn, and are saved with the address and the token', async () => {
    const { page, wrapper } = await open([NONE, CHECKING])
    page.answer('connectProvisioning', undefined)
    expect(wrapper.text()).toContain(en('provisioning.ruleWho', { count: 3 }))
    expect(wrapper.text()).toContain('Wiki')

    await fill(wrapper, ` ${URL} `, 'secret')

    expect(page.called('connectProvisioning')[0]?.args).toEqual([ID, { url: URL, token: 'secret' }])
    expect(status(wrapper)).toBe('CHECKING')
    expect(has(wrapper, 'connection-form')).toBe(false)
    expect(wrapper.html()).not.toContain('secret')
  })

  test('explain an address the API refuses', async () => {
    const { page, wrapper } = await open([NONE])
    page.answer('connectProvisioning', refused(422))
    await fill(wrapper, 'https://10.0.0.1', 'secret')
    expect(wrapper.text()).toContain(en('refused.provisioning'))
  })

  test('are read again while the service is tried, and wait for the admin once it answered', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const { page, wrapper } = await open([CHECKING, stateOf()])
    const reads = () => page.called('getProvisioning').length
    vi.advanceTimersByTime(2_000)
    await settle()
    expect(status(wrapper)).toBe('READY')
    vi.advanceTimersByTime(60_000)
    await settle()
    expect(reads()).toBe(2)
  })

  test('are turned on once confirmed, with how many people it is about', async () => {
    const { page, wrapper } = await open([stateOf(), stateOf({ enabled: true, working: true })])
    page.answer('activateProvisioning', undefined)
    await click(wrapper, en('provisioning.activate'))
    expect(document.body.textContent).toContain(en('provisioning.activateConsequence', { count: 3 }))
    expect(document.body.textContent).toContain(en('provisioning.takeover'))
    await clickInBody(en('provisioning.activateConfirm'))
    expect(page.called('activateProvisioning')[0]?.args).toEqual([ID])
    expect(status(wrapper)).toBe('WORKING')
  })

  test('say that nobody can turn them on while another admin changed the address', async () => {
    const { page, wrapper } = await open([stateOf(), CHECKING])
    page.answer('activateProvisioning', refused(409))
    await click(wrapper, en('provisioning.activate'))
    await clickInBody(en('provisioning.activateConfirm'))
    expect(document.body.textContent).toContain(en('provisioning.movedOn'))
    expect(status(wrapper)).toBe('CHECKING')
  })

  test.each([
    ['FAILED', stateOf({ checkedAt: null, problem: 'UNAUTHORIZED' }), en('provisioning.problem.UNAUTHORIZED')],
    ['PAUSED', stateOf({ accounts: 2, syncedAt: '2026-12-01T10:05:00Z' }), en('provisioning.status.PAUSED')],
    ['BROKEN', stateOf({ enabled: true, problem: 'TLS', problemSince: '2026-12-01T10:05:00Z', working: true }), en('provisioning.problem.TLS')],
    ['BROKEN', stateOf({ enabled: true, problem: 'REFUSED', problemSince: '2026-12-01T10:05:00Z' }), en('provisioning.refusesAll')],
    ['DONE', DONE, en('provisioning.status.DONE')],
  ] as const)('show %s in words', async (expected, state, words) => {
    const { wrapper } = await open([state])
    expect(status(wrapper)).toBe(expected)
    expect(text(wrapper, 'provisioning-status')).toContain(words)
  })

  test('are paused once confirmed, tried again and sent again', async () => {
    const { page, wrapper } = await open([DONE, DONE, DONE, stateOf({ accounts: 3 })])
    page.answer('checkProvisioning', undefined)
    page.answer('syncProvisioning', undefined)
    page.answer('pauseProvisioning', undefined)
    expect(text(wrapper, 'provisioning-accounts')).toBe('3 of 3')
    await click(wrapper, en('provisioning.check'))
    await click(wrapper, en('provisioning.sync'))
    await click(wrapper, en('provisioning.pause'))
    expect(document.body.textContent).toContain(en('provisioning.pauseConsequence'))
    await clickInBody(en('provisioning.pauseConfirm'))
    for (const operation of ['checkProvisioning', 'syncProvisioning', 'pauseProvisioning'] as const) {
      expect(page.called(operation)[0]?.args).toEqual([ID])
    }
    expect(status(wrapper)).toBe('PAUSED')
  })

  test('take another address only together with the token', async () => {
    const { page, wrapper } = await open([DONE, CHECKING])
    page.answer('connectProvisioning', undefined)
    await click(wrapper, en('provisioning.change'))
    const token = document.body.querySelector<HTMLInputElement>('input[name="scim-token"]')
    const url = document.body.querySelector<HTMLInputElement>('input[name="scim-url"]')
    expect([url?.value, token?.value, token?.required, token?.type]).toEqual([URL, '', true, 'password'])
    if (token) {
      token.value = 'another'
      token.dispatchEvent(new Event('input'))
    }
    document.body.querySelector('form')?.dispatchEvent(new Event('submit', { cancelable: true }))
    await settle()
    expect(page.called('connectProvisioning')[0]?.args).toEqual([ID, { url: URL, token: 'another' }])
    expect(status(wrapper)).toBe('CHECKING')
    expect(document.body.querySelector('form')).toBeNull()
  })

  test('list whom the service refused, with a link to their card', async () => {
    const { wrapper } = await open([
      stateOf({ enabled: true, problemCount: 120, problems: [{ userId: USER, problem: 'CONFLICT' }] }),
    ])
    const row = wrapper.get('[data-testid="provisioning-problem"]')
    expect(row.text()).toContain(en('provisioning.problem.CONFLICT'))
    expect(row.get('a').attributes('href')).toBe(`/console/admin/users/${USER}`)
    expect(wrapper.text()).toContain(en('import.firstIssues', { shown: '1', all: '120' }))
  })

  test('are removed once confirmed, and start over', async () => {
    const { page, wrapper } = await open([DONE, NONE])
    page.answer('removeProvisioning', undefined)
    await click(wrapper, en('provisioning.remove'))
    expect(document.body.textContent).toContain(en('provisioning.removeConsequence'))
    await clickInBody(en('provisioning.removeConfirm'))
    expect(page.called('removeProvisioning')[0]?.args).toEqual([ID])
    expect(has(wrapper, 'connection-form')).toBe(true)
  })

  test('on FREE offer Hub in place of the form', async () => {
    const { wrapper } = await open([NONE], FREE)
    expect(has(wrapper, 'connection-form')).toBe(false)
    await wrapper.get('[data-testid="hub-action"]').trigger('click')
    await settle()
    expect(document.body.textContent).toContain(en('hub.feature.OUTBOUND_SCIM'))
  })

  test('after a downgrade can still be paused and removed, and say that nothing is sent', async () => {
    const { wrapper } = await open([DONE], FREE)
    expect(text(wrapper, 'provisioning-unpaid')).toBe(en('provisioning.unpaid'))
    expect(['check', 'sync', 'change'].map((it) => hasButton(wrapper, en(`provisioning.${it}` as 'provisioning.check')))).toEqual([false, false, false])
    expect(hasButton(wrapper, en('provisioning.pause'))).toBe(true)
    expect(hasButton(wrapper, en('provisioning.remove'))).toBe(true)
  })

  test('of a service that is gone say so', async () => {
    const page = await adminAt(`/admin/service-providers/${ID}/provisioning`)
    page.answer('getServiceProvider', refused(404))
    page.answer('getProvisioning', refused(404))
    mounted = await page.start()
    expect(text(mounted, 'no-such-service-provider')).toBe(en('service.missing'))
  })

  describe('of a product of the platform', () => {
    const ofProduct = (state: Provisioning): Provisioning => ({ ...state, address: 'PRODUCT' })
    const ON = ofProduct(stateOf({ url: null, enabled: true, checkedAt: null, working: true }))

    test('are turned on without an address', async () => {
      const { page, wrapper } = await open([ofProduct(NONE), ON])
      page.answer('activateProvisioning', undefined)
      expect(has(wrapper, 'connection-form')).toBe(false)
      expect(wrapper.text()).toContain(en('provisioning.aboutProduct'))
      expect(wrapper.text()).toContain(en('provisioning.ruleDataProduct'))
      await click(wrapper, en('provisioning.activate'))
      expect(document.body.textContent).toContain(en('provisioning.activateConsequence', { count: 3 }))
      await clickInBody(en('provisioning.activateConfirm'))
      expect(page.called('activateProvisioning')[0]?.args).toEqual([ID])
      expect(status(wrapper)).toBe('WORKING')
    })

    test('are paused, sent again and removed, and nobody tries or changes an address', async () => {
      const { wrapper } = await open([ofProduct(DONE)])
      expect(status(wrapper)).toBe('DONE')
      expect(has(wrapper, 'provisioning-url')).toBe(false)
      const shown = (['check', 'change', 'sync', 'pause', 'remove'] as const).filter((it) => hasButton(wrapper, en(`provisioning.${it}`)))
      expect(shown).toEqual(['sync', 'pause', 'remove'])
      expect(wrapper.text()).toContain(en('provisioning.removeProduct'))
    })

    test('paused before the first sync can be turned on again', async () => {
      const { wrapper } = await open([ofProduct(stateOf({ url: null, checkedAt: null }))])
      expect(status(wrapper)).toBe('PAUSED')
      expect(hasButton(wrapper, en('provisioning.activate'))).toBe(true)
    })

    test('that fails say so without a reason the admin could do nothing about', async () => {
      const { wrapper } = await open([ofProduct(stateOf({ enabled: true, checkedAt: null, problem: 'UNAUTHORIZED', problemSince: '2026-12-01T10:05:00Z' }))])
      expect(status(wrapper)).toBe('BROKEN')
      expect(text(wrapper, 'provisioning-status')).toContain(en('provisioning.productFails'))
      expect(text(wrapper, 'provisioning-status')).not.toContain(en('provisioning.problem.UNAUTHORIZED'))
    })

    test('that takes none offer nothing, and say when it stopped taking them', async () => {
      const { wrapper } = await open([{ ...NONE, address: 'NONE' }])
      expect(text(wrapper, 'provisioning-none')).toBe(en('provisioning.takesNone'))
      expect(hasButton(wrapper, en('provisioning.activate'))).toBe(false)
      mounted?.unmount()

      const later = await open([{ ...DONE, address: 'NONE' }])
      expect(status(later.wrapper)).toBe('UNAVAILABLE')
      expect(hasButton(later.wrapper, en('provisioning.sync'))).toBe(false)
      expect(hasButton(later.wrapper, en('provisioning.pause'))).toBe(true)
    })

    test('on FREE offer Hub', async () => {
      const { wrapper } = await open([ofProduct(NONE)], FREE)
      expect(wrapper.get('[data-testid="hub-action"]').text()).toContain(en('provisioning.activate'))
      expect(hasButton(wrapper, en('provisioning.activateConfirm'))).toBe(false)
    })
  })

  test('in Russian', async () => {
    const { page, wrapper } = await open([DONE])
    page.i18n.locale.value = 'ru'
    await settle()
    expect(wrapper.get('h1').text()).toBe(textsIn('ru')('provisioning.title'))
    expect(text(wrapper, 'provisioning-accounts')).toBe('3 из 3')
  })
})
