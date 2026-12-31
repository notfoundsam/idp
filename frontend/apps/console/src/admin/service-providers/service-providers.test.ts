import type { Entitlements, ListedUser, ServiceProvider, SigningKey, VersionedServiceProvider } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import {
  adminAt,
  adminSessions,
  bodyGet,
  button,
  chooseFrom,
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
  PHONE,
  refused,
  settle,
  submit,
  textsIn,
} from '../../testing'
import { metadataTooLarge } from '../admin'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

async function start(page: Awaited<ReturnType<typeof adminAt>>) {
  mounted = await page.start()
  return mounted
}

/** The console of an admin whose browser asks for [language]. */
async function adminIn(language: string, path: string, entitlements: Entitlements = HUB) {
  const page = await consoleAt(path, { languages: [language] })
  page.answer('getSessions', adminSessions())
  page.answer('getFactors', factorsWith())
  page.answer('getEntitlements', entitlements)
  return page
}

/** The console of an admin on a phone, where a list shows a card for each row. */
async function adminOnPhone(path: string) {
  const page = await consoleAt(path, { width: PHONE })
  page.answer('getSessions', adminSessions())
  page.answer('getFactors', factorsWith())
  page.answer('getEntitlements', HUB)
  return page
}

const SP = '0b9f7e3c-5a1d-4c2e-8f6b-2d4a9c1e7b30'
const CAROL = '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47'
const DAVE = '9a1e6c42-3f0b-4d8e-b7a5-1c2d3e4f5a60'
const listed = (id: string, overrides: Partial<ListedUser> = {}): ListedUser => ({
  id,
  email: `${id}@acme.test`,
  username: null,
  name: null,
  role: 'USER',
  status: 'ACTIVE',
  ...overrides,
})
const pageOf = (...users: ListedUser[]) => ({ users, next: null })
const WIKI = { id: SP, entityId: 'https://wiki.example/saml', name: 'Wiki', product: false, enabled: true }

const providerWith = (overrides: Partial<ServiceProvider> = {}): ServiceProvider => ({
  ...WIKI,
  acs: [
    { index: 0, url: 'https://wiki.example/saml/acs', isDefault: true },
    { index: 1, url: 'https://wiki.example/saml/acs2', isDefault: false },
  ],
  authnRequestsSigned: true,
  signingCertificates: [{ sha256Fingerprint: 'AB:CD:EF', notAfter: '2027-01-01T00:00:00Z' }],
  settings: { nameIdFormat: 'PERSISTENT', signedPart: 'ASSERTION', signatureAlgorithm: 'RSA_PSS_SHA256', attributes: [] },
  ...overrides,
})

const versioned = (version: string, overrides: Partial<ServiceProvider> = {}): VersionedServiceProvider => ({
  serviceProvider: providerWith(overrides),
  version,
})

const notice = (wrapper: VueWrapper) => wrapper.get('[data-testid="admin-notice"]').text()
const alert = (wrapper: VueWrapper) => wrapper.get('[role="alert"]').text()
const has = (wrapper: VueWrapper, selector: string) => wrapper.find(selector).exists()
const dialog = () => document.querySelector<HTMLElement>('[role="alertdialog"], [role="dialog"]')
const explanation = () => document.querySelector('[data-testid="hub-explanation"]')
const hubActions = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="hub-action"]').map((it) => it.text())
const banners = (wrapper: VueWrapper) => wrapper.findAll('[data-testid="hub-banner"]')

describe('a product of the platform', () => {
  const BOARD = { ...WIKI, name: 'Board', product: true }

  test('is marked in the list and cannot be removed from there', async () => {
    const page = await adminAt('/admin/service-providers')
    page.answer('listServiceProviders', [BOARD, { ...WIKI, id: CAROL }, { ...BOARD, id: DAVE, enabled: false }])
    const wrapper = await start(page)
    expect(wrapper.findAll('[data-testid="service-provider-item"]').map((it) => it.findAll('[data-testid$="-badge"]').length)).toEqual([1, 0, 2])
    await expect(chooseFrom('Actions for Board', 'Remove service')).rejects.toThrow()
  })

  test('shows its settings to read, no removal, and still takes users', async () => {
    const page = await adminAt(`/admin/service-providers/${SP}`)
    page.answer('getServiceProvider', versioned('"1"', { ...BOARD, enabled: false }))
    page.answer('listAssignedUsers', pageOf())
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    const wrapper = await start(page)
    expect(has(wrapper, '[data-testid="settings-form"]')).toBe(false)
    expect(wrapper.get('[data-testid="product-settings"]').text()).toContain(en('service.signedPart'))
    expect(wrapper.get('[data-testid="product-note"]').text()).toBe(en('service.productNote'))
    expect(wrapper.get('[data-testid="product-stopped"]').text()).toBe(en('service.stopped'))
    expect(hasButton(wrapper, en('services.remove'))).toBe(false)
    expect(has(wrapper, '[data-testid="provisioning-link"]')).toBe(true)
    expect(has(wrapper, '[data-testid="pick-form"]')).toBe(true)
  })

  test('says the same on the free plan, without the badge of Hub on its settings', async () => {
    const page = await adminAt(`/admin/service-providers/${SP}`, FREE)
    page.answer('getServiceProvider', versioned('"1"', BOARD))
    page.answer('listAssignedUsers', pageOf())
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    const wrapper = await start(page)
    expect(has(wrapper, '[data-testid="product-note"]')).toBe(true)
    expect(has(wrapper, '[data-testid="product-stopped"]')).toBe(false)
    expect(has(wrapper, '[data-testid="free-actions-note"]')).toBe(false)
  })
})

describe('the list of services', () => {
  async function list(...entitlements: Entitlements[]) {
    const page = await adminAt('/admin/service-providers', ...entitlements)
    page.answer('listServiceProviders', [WIKI], [])
    return page
  }

  test('names each service with its EntityID and leads to its card', async () => {
    const wrapper = await start(await list())
    const item = wrapper.get('[data-testid="service-provider-item"]')
    expect(item.text()).toContain('Wiki')
    expect(item.text()).toContain('https://wiki.example/saml')
    expect(item.get('a').attributes('href')).toBe(`/console/admin/service-providers/${SP}`)
  })

  test('leads to the signing keys, which are not in the menu', async () => {
    const wrapper = await start(await list())
    expect(wrapper.get('[data-testid="signing-keys-link"]').attributes('href')).toBe('/console/admin/signing-keys')
    expect(wrapper.get('[data-testid="admin-nav"]').text()).not.toContain('Signing keys')
  })

  test('is a card for each service on a phone, with its link and its menu', async () => {
    const page = await adminOnPhone('/admin/service-providers')
    page.answer('listServiceProviders', [WIKI])
    const wrapper = await start(page)
    expect(wrapper.find('table').exists()).toBe(false)
    const card = wrapper.get('li[data-testid="service-provider-item"]')
    expect(card.findAll('dt').map((it) => it.text())).toEqual([en('services.name'), en('services.entityId')])
    expect(card.get('a').attributes('href')).toBe(`/console/admin/service-providers/${SP}`)
    expect(card.text()).toContain('https://wiki.example/saml')
    expect(card.get('button[aria-haspopup="menu"]').attributes('aria-label')).toBe('Actions for Wiki')
    await chooseFrom('Actions for Wiki', 'Audit log of this service')
    expect(page.router.currentRoute.value.fullPath).toBe(`/admin/audit?targetType=SERVICE_PROVIDER&targetId=${SP}`)
  })

  test('says when no service is connected', async () => {
    const page = await adminAt('/admin/service-providers')
    page.answer('listServiceProviders', [])
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="no-service-providers"]').text()).toBe(en('services.none'))
    expect(has(wrapper, '[data-testid="service-provider-item"]')).toBe(false)
  })

  test('leads from the menu of a service to its journal', async () => {
    const page = await list()
    await start(page)
    await chooseFrom('Actions for Wiki', 'Audit log of this service')
    expect(page.router.currentRoute.value.fullPath).toBe(`/admin/audit?targetType=SERVICE_PROVIDER&targetId=${SP}`)
  })

  test('removes a service from its menu only after a confirmation, then says so and reads the list anew', async () => {
    const page = await list()
    page.answer('removeServiceProvider', undefined)
    const wrapper = await start(page)

    await chooseFrom('Actions for Wiki', 'Remove service')
    expect(dialog()?.textContent).toContain('Remove Wiki?')
    await clickInBody('Cancel')
    expect(page.called('removeServiceProvider')).toHaveLength(0)
    expect(dialog()).toBeNull()

    await chooseFrom('Actions for Wiki', 'Remove service')
    await clickInBody('Remove for good')
    expect(page.called('removeServiceProvider')[0]?.args).toEqual([SP])
    expect(dialog()).toBeNull()
    expect(notice(wrapper)).toBe('Wiki is removed. Its users can no longer sign in to it.')
    expect(page.called('listServiceProviders')).toHaveLength(2)
    expect(has(wrapper, '[data-testid="no-service-providers"]')).toBe(true)
  })

  test('a removal from the menu that fails is shown in the confirmation, and the service stays', async () => {
    const page = await list()
    page.answer('removeServiceProvider', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await chooseFrom('Actions for Wiki', 'Remove service')
    await clickInBody('Remove for good')
    expect(dialog()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(freshLoginTo('/admin/service-providers'))
    expect(has(wrapper, '[data-testid="admin-notice"]')).toBe(false)
    expect(wrapper.findAll('[data-testid="service-provider-item"]')).toHaveLength(1)
  })

  test('on HUB connects a service from the header, and has no Hub marks', async () => {
    const wrapper = await start(await list(HUB))
    expect(hubActions(wrapper)).toEqual([])
    expect(banners(wrapper)).toHaveLength(0)
    expect(button(wrapper, 'Connect a service').exists()).toBe(true)
  })

  test('on FREE are listed and removed, but connecting one is a Hub action that never calls the API', async () => {
    const page = await list(FREE)
    page.answer('removeServiceProvider', undefined)
    const wrapper = await start(page)

    expect(wrapper.findAll('[data-testid="service-provider-item"]')).toHaveLength(1)
    expect(hubActions(wrapper)).toEqual(['Connect a service Hub'])
    expect(banners(wrapper)).toHaveLength(0)

    await click(wrapper, 'Connect a service Hub')
    expect(explanation()?.textContent).toContain(en('hub.feature.CUSTOM_APPS'))
    expect(document.querySelector('[data-testid="import-form"]')).toBeNull()
    expect(page.called('registerServiceProvider')).toHaveLength(0)
    inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
    await settle()

    await chooseFrom('Actions for Wiki', 'Remove service')
    await clickInBody('Remove for good')
    expect(page.called('removeServiceProvider')[0]?.args).toEqual([SP])
  })

  test('offers no way to connect while the plan is unread', async () => {
    const page = await list(refused(500) as unknown as Entitlements)
    const wrapper = await start(page)
    expect(hasButton(wrapper, 'Connect a service')).toBe(false)
    expect(hubActions(wrapper)).toEqual([])
    expect(wrapper.findAll('[data-testid="service-provider-item"]')).toHaveLength(1)
  })

  test('in Russian', async () => {
    const page = await adminIn('ru-RU', '/admin/service-providers')
    page.answer('listServiceProviders', [WIKI])
    const ru = textsIn('ru')
    const wrapper = await start(page)
    expect(wrapper.get('h1').text()).toBe(ru('nav.serviceProviders'))
    expect(wrapper.text()).toContain(ru('services.list'))
    expect(button(wrapper, ru('services.connect')).exists()).toBe(true)
  })
})

describe('connecting a service', () => {
  async function importing(...answers: unknown[]) {
    const page = await adminAt('/admin/service-providers')
    page.answer('listServiceProviders', [])
    page.answer('registerServiceProvider', ...answers)
    page.answer('getServiceProvider', versioned('"1"'))
    page.answer('listAssignedUsers', pageOf())
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    const wrapper = await start(page)
    await click(wrapper, 'Connect a service')
    await bodyGet('#sp-name').setValue('  Wiki ')
    return { page, wrapper }
  }

  async function pick(file: File) {
    const input = bodyGet('#sp-metadata')
    Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
    await input.trigger('change')
  }

  async function send() {
    await bodyGet('[data-testid="import-form"]').trigger('submit')
    await settle()
  }

  const refusal = () => bodyGet('[data-testid="import-form"] [role="alert"]').text()

  test('uploads the name and the file, then leads to the card of the new service', async () => {
    const { page, wrapper } = await importing(SP)
    expect(dialog()?.textContent).toContain(en('services.connectDescription', { kib: 128 }))
    const file = new File(['<md:EntityDescriptor/>'], 'wiki.xml', { type: 'text/xml' })
    await pick(file)
    await send()
    expect(page.called('registerServiceProvider')[0]?.args).toEqual(['Wiki', file])
    expect(page.router.currentRoute.value.fullPath).toBe(`/admin/service-providers/${SP}`)
    expect(notice(wrapper)).toBe('Wiki is connected. Nobody is assigned to it yet, so nobody signs in to it.')
    expect(dialog()).toBeNull()
  })

  test('refuses a file over 128 KiB before sending it', async () => {
    const { page } = await importing(SP)
    await pick(new File(['x'.repeat(128 * 1024 + 1)], 'big.xml'))
    await send()
    expect(page.called('registerServiceProvider')).toHaveLength(0)
    expect(refusal()).toBe(metadataTooLarge(en))
  })

  test('sends nothing without a file', async () => {
    const { page } = await importing(SP)
    await send()
    expect(page.called('registerServiceProvider')).toHaveLength(0)
  })

  test('an old login leads to a fresh one before the service is connected', async () => {
    const { page } = await importing(refused(403, 'reauthentication_required'))
    await pick(new File(['<md:EntityDescriptor/>'], 'wiki.xml'))
    await send()
    expect(bodyGet('[data-testid="import-form"] [role="alert"] a').attributes('href')).toBe(freshLoginTo('/admin/service-providers'))
    expect(page.router.currentRoute.value.name).toBe('service-providers')
  })

  test.each([
    [422, en('refused.metadata')],
    [409, en('refused.entityIdTaken')],
    [413, metadataTooLarge(en)],
  ])('a refusal with %i names why, and the dialog stays with the name', async (status, message) => {
    const { page } = await importing(refused(status))
    await pick(new File(['<md:EntityDescriptor/>'], 'wiki.xml'))
    await send()
    expect(refusal()).toBe(message)
    expect(bodyGet<HTMLInputElement>('#sp-name').element.value).toBe('  Wiki ')
    expect(page.router.currentRoute.value.name).toBe('service-providers')
  })

  test('a refusal for the plan closes the dialog and opens its explanation, and the page keeps the reason', async () => {
    const { page, wrapper } = await importing(refused(403, 'feature_required'))
    await pick(new File(['<md:EntityDescriptor/>'], 'wiki.xml'))
    await send()
    expect(document.querySelector('[data-testid="import-form"]')).toBeNull()
    expect(explanation()?.textContent).toContain(en('hub.refused'))
    expect(page.router.currentRoute.value.name).toBe('service-providers')
    expect(wrapper.get('[role="alert"]').text()).toBe(en('problem.planLacksFeature'))
  })

  test('opened anew starts empty, without the refusal or the file of the one before', async () => {
    const { page, wrapper } = await importing(refused(422), SP)
    await pick(new File(['<md:EntityDescriptor/>'], 'wiki.xml'))
    await send()
    expect(refusal()).toBe(en('refused.metadata'))
    inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
    await settle()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)

    await click(wrapper, 'Connect a service')
    expect(bodyGet<HTMLInputElement>('#sp-name').element.value).toBe('')
    expect(document.querySelector('[data-testid="import-form"] [role="alert"]')).toBeNull()
    await bodyGet('#sp-name').setValue('Wiki')
    await send()
    expect(page.called('registerServiceProvider')).toHaveLength(1)
  })
})

describe('the card of a service', () => {
  async function card({
    providers = [versioned('"1"')],
    assigned = [[]],
    pages = assigned.map((it) => pageOf(...it)),
    entitlements = [HUB],
  }: { providers?: unknown[]; assigned?: ListedUser[][]; pages?: unknown[]; entitlements?: Entitlements[] } = {}) {
    const page = await adminAt(`/admin/service-providers/${SP}`, ...entitlements)
    page.answer('getServiceProvider', ...providers)
    page.answer('listAssignedUsers', ...pages)
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    return page
  }

  const field = (wrapper: VueWrapper, selector: string) => wrapper.get(selector).element as HTMLInputElement

  test('shows what the metadata said and links to the journal of the service', async () => {
    const page = await card()
    const wrapper = await start(page)
    expect(page.called('getServiceProvider')[0]?.args).toEqual([SP])
    expect(wrapper.get('[data-testid="sp-name"]').text()).toBe('Wiki')
    expect(wrapper.get('[data-testid="sp-entity-id"]').text()).toBe('https://wiki.example/saml')
    expect(wrapper.get('[data-testid="sp-requests-signed"]').text()).toBe(en('service.requestsSignedYes'))
    expect(wrapper.findAll('[data-testid="sp-acs"]').map((it) => it.text())).toEqual([
      'https://wiki.example/saml/acs (default)',
      'https://wiki.example/saml/acs2',
    ])
    expect(wrapper.get('[data-testid="sp-certificate"]').text()).toContain('AB:CD:EF')
    expect(wrapper.get('[data-testid="sp-journal"]').attributes('href')).toBe(
      `/console/admin/audit?targetType=SERVICE_PROVIDER&targetId=${SP}`,
    )
    expect(wrapper.get('[data-testid="no-assigned-users"]').text()).toBe(en('service.nobody'))
  })

  test('says that access was revoked also when nobody is left assigned', async () => {
    const page = await card({ assigned: [[listed(CAROL)], []] })
    page.answer('unassignUsers', undefined)
    const wrapper = await start(page)
    await wrapper.get(`#revoke-${CAROL}`).setValue(true)
    await submit(wrapper, 'revoke-form')
    expect(notice(wrapper)).toContain('1 user can no longer sign in to it')
    expect(has(wrapper, '[data-testid="no-assigned-users"]')).toBe(true)
  })

  test('lets a group in, links to it and takes it away', async () => {
    const group = { id: 'g1', name: 'Sales', description: null, members: 3, managed: false }
    const page = await adminAt(`/admin/service-providers/${SP}`)
    page.answer('getServiceProvider', versioned('"1"'))
    page.answer('listAssignedUsers', pageOf())
    page.answer('listAssignedGroups', [], [group], [])
    page.answer('listGroups', [group])
    page.answer('assignGroups', undefined)
    page.answer('unassignGroups', undefined)
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="no-links"]').text()).toBe(en('service.noGroups'))

    await wrapper.get('#link-pick').setValue('g1')
    await submit(wrapper, 'link-form')
    expect(page.called('assignGroups')[0]?.args).toEqual([SP, ['g1']])
    expect(wrapper.get('[data-testid="linked"] a').attributes('href')).toBe('/console/admin/groups/g1')
    expect(has(wrapper, '[data-testid="link-form"]')).toBe(false)

    await wrapper.get(`[aria-label="${en('group.unlinkNamed', { name: 'Sales' })}"]`).trigger('click')
    await settle()
    expect(page.called('unassignGroups')[0]?.args).toEqual([SP, ['g1']])
    expect(has(wrapper, '[data-testid="no-links"]')).toBe(true)
  })

  test('of a service that signs nothing and has no certificates says so', async () => {
    const page = await card({ providers: [versioned('"1"', { authnRequestsSigned: false, signingCertificates: [] })] })
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="sp-requests-signed"]').text()).toBe(en('service.requestsSignedNo'))
    expect(wrapper.text()).toContain(en('service.noCertificates'))
  })

  test('of a service that is gone says so', async () => {
    const page = await adminAt(`/admin/service-providers/${SP}`)
    page.answer('getServiceProvider', refused(404))
    page.answer('listAssignedUsers', refused(404))
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="no-such-service-provider"]').text()).toBe(en('service.missing'))
  })

  test('saves the settings with the version they were read with, then with the next one', async () => {
    const page = await card({ providers: [versioned('"1"'), versioned('"2"')] })
    page.answer('saveServiceProviderSettings', '"2"', '"3"')
    const wrapper = await start(page)
    expect((wrapper.get('#sp-name-id').element as HTMLSelectElement).value).toBe('PERSISTENT')
    expect(has(wrapper, '[data-testid="read-only-settings"]')).toBe(false)

    await wrapper.get('#sp-name-id').setValue('EMAIL')
    await wrapper.get('#sp-algorithm').setValue('RSA_SHA256')
    await wrapper.get('input[value="PHONE"]').setValue(true)
    await wrapper.get('input[value="EMAIL"]').setValue(true)
    await submit(wrapper, 'settings-form')
    expect(page.called('saveServiceProviderSettings')[0]?.args).toEqual([
      SP,
      { nameIdFormat: 'EMAIL', signedPart: 'ASSERTION', signatureAlgorithm: 'RSA_SHA256', attributes: ['EMAIL', 'PHONE'] },
      '"1"',
    ])
    expect(wrapper.get('[data-testid="settings-saved"]').text()).toBe(en('service.saved'))

    await submit(wrapper, 'settings-form')
    expect(page.called('saveServiceProviderSettings')[1]?.args[2]).toBe('"2"')
  })

  test('saved meanwhile by someone else offers to load their version, and the change is made again on top of it', async () => {
    const theirs = versioned('"2"', {
      settings: { nameIdFormat: 'PERSISTENT', signedPart: 'BOTH', signatureAlgorithm: 'RSA_PSS_SHA256', attributes: ['DISPLAY_NAME'] },
    })
    const page = await card({ providers: [versioned('"1"'), theirs] })
    page.answer('saveServiceProviderSettings', refused(412), '"3"')
    const wrapper = await start(page)

    await wrapper.get('#sp-name-id').setValue('EMAIL')
    await submit(wrapper, 'settings-form')
    expect(wrapper.get('[data-testid="settings-conflict"]').text()).toContain('Someone else saved the settings')
    expect(has(wrapper, '[data-testid="settings-saved"]')).toBe(false)
    expect((wrapper.get('#sp-name-id').element as HTMLSelectElement).value).toBe('EMAIL')

    await click(wrapper, 'Load the current settings')
    expect(has(wrapper, '[data-testid="settings-conflict"]')).toBe(false)
    expect((wrapper.get('#sp-name-id').element as HTMLSelectElement).value).toBe('PERSISTENT')
    expect((wrapper.get('#sp-signed-part').element as HTMLSelectElement).value).toBe('BOTH')
    expect(field(wrapper, 'input[value="DISPLAY_NAME"]').checked).toBe(true)

    await wrapper.get('#sp-name-id').setValue('EMAIL')
    await submit(wrapper, 'settings-form')
    expect(page.called('saveServiceProviderSettings')[1]?.args).toEqual([
      SP,
      { nameIdFormat: 'EMAIL', signedPart: 'BOTH', signatureAlgorithm: 'RSA_PSS_SHA256', attributes: ['DISPLAY_NAME'] },
      '"2"',
    ])
    expect(has(wrapper, '[data-testid="settings-saved"]')).toBe(true)
  })

  test('an old login leads to a fresh one before the settings are saved', async () => {
    const page = await card()
    page.answer('saveServiceProviderSettings', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await submit(wrapper, 'settings-form')
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo(`/admin/service-providers/${SP}#settings`))
  })

  test('assigns every selected user in one request, each found by the whole address', async () => {
    const page = await card({
      assigned: [
        [],
        [
          listed(CAROL),
          listed(DAVE, { role: 'TENANT_ADMIN', status: 'INVITED' }),
        ],
      ],
    })
    page.answer(
      'searchUsers',
      [{ id: CAROL, role: 'USER', status: 'ACTIVE' }],
      [],
      [{ id: DAVE, role: 'TENANT_ADMIN', status: 'INVITED' }],
      [{ id: CAROL, role: 'USER', status: 'ACTIVE' }],
    )
    page.answer('assignUsers', undefined)
    const wrapper = await start(page)

    for (const email of [' carol@acme.test ', 'nobody@acme.test', 'dave@acme.test', 'Carol@acme.test']) {
      await wrapper.get('#pick-login').setValue(email)
      await submit(wrapper, 'pick-form')
    }
    expect(page.called('searchUsers').map((it) => it.args[0])).toEqual([
      'carol@acme.test',
      'nobody@acme.test',
      'dave@acme.test',
      'Carol@acme.test',
    ])
    expect(wrapper.findAll('[data-testid="picked-user"] .picked-user__login').map((it) => it.text())).toEqual([
      'carol@acme.test',
      'dave@acme.test',
    ])
    expect(has(wrapper, '[data-testid="pick-no-user"]')).toBe(false)

    await click(wrapper, 'Assign selected')
    expect(page.called('assignUsers')[0]?.args).toEqual([SP, [CAROL, DAVE]])
    expect(notice(wrapper)).toBe('2 users are assigned to it now.')
    expect(wrapper.findAll('[data-testid="picked-user"]')).toHaveLength(0)
    expect(wrapper.findAll('[data-testid="assigned-user"]').map((it) => it.get('a').attributes('href'))).toEqual([
      `/console/admin/users/${CAROL}`,
      `/console/admin/users/${DAVE}`,
    ])
  })

  test('says when no user has the login, and a user left out is not assigned', async () => {
    const page = await card()
    page.answer('searchUsers', [], [{ id: CAROL, role: 'USER', status: 'ACTIVE' }], [{ id: DAVE, role: 'USER', status: 'ACTIVE' }])
    page.answer('assignUsers', undefined)
    const wrapper = await start(page)

    await wrapper.get('#pick-login').setValue('nobody@acme.test')
    await submit(wrapper, 'pick-form')
    expect(wrapper.get('[data-testid="pick-no-user"]').text()).toBe('No user has the email or username nobody@acme.test.')
    expect(hasButton(wrapper, 'Assign selected')).toBe(false)

    for (const email of ['carol@acme.test', 'dave@acme.test']) {
      await wrapper.get('#pick-login').setValue(email)
      await submit(wrapper, 'pick-form')
    }
    await wrapper.findAll('[data-testid="picked-user"]')[0]?.get('button').trigger('click')
    await click(wrapper, 'Assign selected')
    expect(page.called('assignUsers')[0]?.args).toEqual([SP, [DAVE]])
    expect(notice(wrapper)).toBe('1 user is assigned to it now.')
  })

  test('assigns by a username too, and marks who cannot sign in without an email', async () => {
    const known: ServiceProvider['settings'] = { ...providerWith().settings, nameIdFormat: 'EMAIL' }
    const page = await adminAt(`/admin/service-providers/${SP}`)
    page.answer('getServiceProvider', versioned('"1"', { settings: known }))
    page.answer('listAssignedUsers', pageOf(listed(CAROL)), pageOf(listed(CAROL), listed(DAVE, { email: null, username: '00123' })))
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    page.answer('searchUsers', [{ id: DAVE, role: 'USER', status: 'ACTIVE' }])
    page.answer('assignUsers', undefined)
    const wrapper = await start(page)
    expect(wrapper.get('[data-testid="needs-email"]').text()).toContain(en('service.needsEmail'))
    expect(wrapper.get('[data-testid="needs-email"] a').attributes('href')).toBe(`/console/admin/users?service=${SP}`)
    expect(has(wrapper, '[data-testid="lacks-email"]')).toBe(false)

    expect(wrapper.get('#pick-login').attributes('type')).toBe('text')
    await wrapper.get('#pick-login').setValue('00123')
    await submit(wrapper, 'pick-form')
    expect(wrapper.get('[data-testid="picked-user"]').text()).toContain('00123')
    await click(wrapper, 'Assign selected')
    expect(notice(wrapper)).toBe('1 user is assigned to it now.')
    const marked = wrapper.findAll('[data-testid="assigned-user"]').map((it) => [it.get('label').text(), it.find('[data-testid="lacks-email"]').exists()])
    expect(marked).toEqual([
      [`${CAROL}@acme.test`, false],
      ['00123', true],
    ])

    await wrapper.get('#sp-name-id').setValue('PERSISTENT')
    expect(has(wrapper, '[data-testid="lacks-email"]')).toBe(true)
  })

  test('marks nobody when the service does not know its users by the email', async () => {
    const wrapper = await start(await card({ assigned: [[listed(DAVE, { email: null, username: '00123' })]] }))
    expect(wrapper.get('[data-testid="assigned-user"]').text()).toContain('00123')
    expect(has(wrapper, '[data-testid="lacks-email"]')).toBe(false)
    expect(has(wrapper, '[data-testid="needs-email"]')).toBe(false)
  })

  test('a selection with a user who is gone assigns nobody and says so', async () => {
    const page = await card()
    page.answer('searchUsers', [{ id: CAROL, role: 'USER', status: 'ACTIVE' }])
    page.answer('assignUsers', refused(404))
    const wrapper = await start(page)
    await wrapper.get('#pick-login').setValue('carol@acme.test')
    await submit(wrapper, 'pick-form')
    await click(wrapper, 'Assign selected')
    expect(alert(wrapper)).toBe(en('refused.userGone'))
    expect(wrapper.findAll('[data-testid="picked-user"]')).toHaveLength(1)
  })

  test('an old login leads to a fresh one before the users are assigned', async () => {
    const page = await card()
    page.answer('searchUsers', [{ id: CAROL, role: 'USER', status: 'ACTIVE' }])
    page.answer('assignUsers', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await wrapper.get('#pick-login').setValue('carol@acme.test')
    await submit(wrapper, 'pick-form')
    await click(wrapper, 'Assign selected')
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo(`/admin/service-providers/${SP}#assign`))
    expect(wrapper.findAll('[data-testid="picked-user"]')).toHaveLength(1)
  })

  test('revokes the checked users in one request and reads them anew', async () => {
    const page = await card({
      assigned: [
        [
          listed(CAROL),
          listed(DAVE, { name: 'Dave Dale', status: 'BLOCKED' }),
        ],
        [listed(DAVE, { name: 'Dave Dale', status: 'BLOCKED' })],
      ],
    })
    page.answer('unassignUsers', undefined)
    const wrapper = await start(page)
    expect(button(wrapper, 'Revoke selected').element.disabled).toBe(true)
    expect(wrapper.get(`label[for="revoke-${CAROL}"]`).text()).toBe(`${CAROL}@acme.test`)

    await wrapper.get(`#revoke-${CAROL}`).setValue(true)
    await submit(wrapper, 'revoke-form')
    expect(page.called('unassignUsers')[0]?.args).toEqual([SP, [CAROL]])
    expect(notice(wrapper)).toContain('1 user can no longer sign in to it')
    expect(wrapper.findAll('[data-testid="assigned-user"]').map((it) => it.text())).toEqual([expect.stringContaining(DAVE)])
  })

  test('shows more of the users it has, a page at a time', async () => {
    const page = await card({ pages: [{ users: [listed(CAROL)], next: CAROL }, { users: [listed(DAVE, { name: 'Dave Dale' })], next: null }] })
    const wrapper = await start(page)
    await click(wrapper, en('users.more'))
    expect(page.called('listAssignedUsers').map((it) => it.args)).toEqual([
      [SP, undefined],
      [SP, CAROL],
    ])
    expect(wrapper.findAll('[data-testid="assigned-user"]').map((it) => it.text())).toEqual([
      expect.stringContaining(`${CAROL}@acme.test`),
      expect.stringContaining('Dave Dale'),
    ])
    expect(hasButton(wrapper, en('users.more'))).toBe(false)
  })

  test('a revocation that fails is shown and keeps the users checked', async () => {
    const page = await card({ assigned: [[listed(CAROL)]] })
    page.answer('unassignUsers', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await wrapper.get(`#revoke-${CAROL}`).setValue(true)
    await submit(wrapper, 'revoke-form')
    expect(wrapper.get('[data-testid="revoke-form"] [role="alert"] a').attributes('href')).toBe(freshLoginTo(`/admin/service-providers/${SP}#users`))
    expect(field(wrapper, `#revoke-${CAROL}`).checked).toBe(true)
  })

  test('is removed only after a confirmation in the danger zone, then leads back to the services with a notice', async () => {
    const page = await card()
    page.answer('removeServiceProvider', undefined)
    page.answer('listServiceProviders', [])
    const wrapper = await start(page)
    expect(wrapper.text()).toContain(en('page.dangerZone'))

    await click(wrapper, 'Remove service')
    expect(dialog()?.textContent).toContain('Remove Wiki?')
    await clickInBody('Cancel')
    expect(page.called('removeServiceProvider')).toHaveLength(0)

    await click(wrapper, 'Remove service')
    await clickInBody('Remove for good')
    expect(page.called('removeServiceProvider')[0]?.args).toEqual([SP])
    expect(page.router.currentRoute.value.name).toBe('service-providers')
    expect(notice(wrapper)).toBe('Wiki is removed. Its users can no longer sign in to it.')
    expect(dialog()).toBeNull()
    expect(page.queries.getQueryCache().findAll({ queryKey: ['admin', 'service-providers', SP] })).toEqual([])
  })

  test('a removal that fails is shown in the confirmation, and the card stays', async () => {
    const page = await card()
    page.answer('removeServiceProvider', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, 'Remove service')
    await clickInBody('Remove for good')
    expect(dialog()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(freshLoginTo(`/admin/service-providers/${SP}#danger`))
    expect(page.router.currentRoute.value.name).toBe('service-provider')
    expect(wrapper.get('[data-testid="sp-name"]').text()).toBe('Wiki')
  })

  test('on HUB has no Hub marks', async () => {
    const wrapper = await start(await card())
    expect(hubActions(wrapper)).toEqual([])
    expect(banners(wrapper)).toHaveLength(0)
  })

  test('on FREE shows the saved settings as text with no reset, assigns nobody, but still revokes and removes', async () => {
    const page = await card({
      entitlements: [FREE],
      providers: [
        versioned('"1"', {
          settings: { nameIdFormat: 'EMAIL', signedPart: 'BOTH', signatureAlgorithm: 'RSA_SHA256', attributes: ['PHONE', 'EMAIL'] },
        }),
      ],
      assigned: [[listed(CAROL)], []],
    })
    page.answer('unassignUsers', undefined)
    page.answer('removeServiceProvider', undefined)
    page.answer('listServiceProviders', [])
    const wrapper = await start(page)

    const settings = wrapper.get('[data-testid="read-only-settings"]')
    expect(settings.findAll('dd').map((it) => it.text())).toEqual([
      en('nameId.EMAIL'),
      en('signedPart.BOTH'),
      en('algorithm.RSA_SHA256'),
      `${en('attribute.EMAIL')}, ${en('attribute.PHONE')}`,
    ])
    expect(banners(wrapper).map((it) => it.text())).toEqual([expect.stringContaining(en('hub.feature.CUSTOM_APPS'))])
    expect(settings.get('[data-testid="free-actions-note"]').text()).toBe(en('service.freeActions'))
    expect(settings.findAll('button')).toHaveLength(0)
    expect(has(wrapper, '[data-testid="settings-form"]')).toBe(false)
    expect(has(wrapper, '[data-testid="pick-form"]')).toBe(false)
    expect(hubActions(wrapper)).toEqual(['Assign users Hub', 'Let the group in Hub'])

    await click(wrapper, 'Assign users Hub')
    expect(explanation()?.textContent).toContain(en('hub.feature.CONSOLE_USERS'))
    expect(page.called('searchUsers')).toHaveLength(0)
    expect(page.called('assignUsers')).toHaveLength(0)
    inBody<HTMLButtonElement>('button[aria-label="Close"]')[0]?.click()
    await settle()

    await wrapper.get(`#revoke-${CAROL}`).setValue(true)
    await submit(wrapper, 'revoke-form')
    expect(page.called('unassignUsers')[0]?.args).toEqual([SP, [CAROL]])
    await click(wrapper, 'Remove service')
    await clickInBody('Remove for good')
    expect(page.called('removeServiceProvider')[0]?.args).toEqual([SP])
    expect(page.called('saveServiceProviderSettings')).toHaveLength(0)
  })

  test('on FREE says None for a service that receives no attributes', async () => {
    const wrapper = await start(await card({ entitlements: [FREE] }))
    expect(wrapper.findAll('[data-testid="read-only-settings"] dd').at(-1)?.text()).toBe(en('service.noAttributes'))
  })

  test('with only CONSOLE_USERS granted, users are assigned and the settings stay read-only', async () => {
    const page = await card({ entitlements: [{ ...FREE, features: ['CONSOLE_USERS'] }], assigned: [[listed(CAROL)]] })
    const wrapper = await start(page)
    expect(banners(wrapper)).toHaveLength(1)
    expect(has(wrapper, '[data-testid="read-only-settings"]')).toBe(true)
    expect(has(wrapper, '[data-testid="pick-form"]')).toBe(true)
    expect(hubActions(wrapper)).toEqual(['Let the group in Hub'])
    expect(hasButton(wrapper, 'Revoke selected')).toBe(true)
    expect(hasButton(wrapper, 'Save settings')).toBe(false)
  })

  test('with only CUSTOM_APPS granted, the settings are saved and users are revoked, but assigning is a Hub action', async () => {
    const page = await card({ entitlements: [{ ...FREE, features: ['CUSTOM_APPS'] }], assigned: [[listed(CAROL)]] })
    const wrapper = await start(page)
    expect(banners(wrapper)).toHaveLength(0)
    expect(hasButton(wrapper, 'Save settings')).toBe(true)
    expect(has(wrapper, '[data-testid="pick-form"]')).toBe(false)
    expect(hubActions(wrapper)).toEqual(['Assign users Hub', 'Let the group in Hub'])
    expect(hasButton(wrapper, 'Revoke selected')).toBe(true)
    expect(hasButton(wrapper, 'Remove service')).toBe(true)
  })

  test('while the plan is unread claims nothing of Hub, shows the saved settings as text, and still revokes and removes', async () => {
    const page = await card({ entitlements: [refused(500) as unknown as Entitlements], assigned: [[listed(CAROL)]] })
    const wrapper = await start(page)
    expect(banners(wrapper)).toHaveLength(0)
    expect(hubActions(wrapper)).toEqual([])
    expect(has(wrapper, '[data-testid="settings-form"]')).toBe(false)
    expect(wrapper.get('[data-testid="read-only-settings"]').findAll('dt').map((it) => it.text())).toEqual([
      en('service.nameId'),
      en('service.signedPart'),
      en('service.algorithm'),
      en('service.attributes'),
    ])
    expect(has(wrapper, '[data-testid="pick-form"]')).toBe(false)
    expect(hasButton(wrapper, 'Revoke selected')).toBe(true)
    expect(hasButton(wrapper, 'Remove service')).toBe(true)
  })

  test('in Japanese', async () => {
    const page = await adminIn('ja', `/admin/service-providers/${SP}`, FREE)
    page.answer('getServiceProvider', versioned('"1"'))
    page.answer('listAssignedUsers', pageOf())
    page.answer('listAssignedGroups', [])
    page.answer('listGroups', [])
    const ja = textsIn('ja')
    const wrapper = await start(page)
    expect(wrapper.text()).toContain(ja('service.details'))
    expect(wrapper.text()).toContain(ja('service.freeActions'))
    expect(hasButton(wrapper, ja('services.remove'))).toBe(true)
  })
})

describe('the signing keys', () => {
  const ACTIVE: SigningKey = {
    id: 'k1',
    status: 'ACTIVE',
    sha256Fingerprint: '11:11',
    notAfter: '2027-11-04T00:00:00Z',
    createdAt: '2026-11-04T00:00:00Z',
  }
  const NEXT: SigningKey = { ...ACTIVE, id: 'k2', status: 'NEXT', sha256Fingerprint: '22:22' }
  const THIRD: SigningKey = { ...ACTIVE, id: 'k3', status: 'NEXT', sha256Fingerprint: '33:33' }
  const fingerprints = (wrapper: VueWrapper) =>
    wrapper.findAll('[data-testid="signing-key"]').map((it) => [it.attributes('data-status'), it.get('[data-testid="key-fingerprint"]').text()])
  const NEXT_MENU = `Actions for ${en('keys.NEXT')}`

  async function keys(lists: SigningKey[][], ...entitlements: Entitlements[]) {
    const page = await adminAt('/admin/signing-keys', ...entitlements)
    page.answer('listSigningKeys', ...lists)
    return page
  }

  test('name the metadata the services read them from', async () => {
    const wrapper = await start(await keys([[ACTIVE]]))
    expect(wrapper.get('[data-testid="metadata-url"]').attributes('href')).toBe('https://acme.idp.test/saml/metadata')
    expect(fingerprints(wrapper)).toEqual([['ACTIVE', '11:11']])
    expect(wrapper.get('[data-testid="signing-key"]').text()).toContain(en('keys.ACTIVE'))
    expect(hasButton(wrapper, 'Complete rotation')).toBe(false)
    expect(wrapper.findAll('[data-testid="signing-key"] button[aria-haspopup="menu"]')).toHaveLength(0)
  })

  test('rotate: the next key is published first, and completing it asks first', async () => {
    const page = await keys([[ACTIVE], [ACTIVE, NEXT], [{ ...NEXT, status: 'ACTIVE' }], [{ ...NEXT, status: 'ACTIVE' }, THIRD]])
    page.answer('startKeyRotation', 'k2', 'k3')
    page.answer('completeKeyRotation', undefined)
    const wrapper = await start(page)

    await click(wrapper, 'Start rotation')
    expect(page.called('startKeyRotation')).toHaveLength(1)
    expect(notice(wrapper)).toContain('The next key is published')
    expect(fingerprints(wrapper)).toEqual([
      ['ACTIVE', '11:11'],
      ['NEXT', '22:22'],
    ])
    expect(hasButton(wrapper, 'Start rotation')).toBe(false)
    expect(wrapper.text()).toContain(en('keys.completeDescription'))

    await click(wrapper, 'Complete rotation')
    expect(dialog()?.textContent).toContain('fails every sign-in')
    await clickInBody('Cancel')
    expect(page.called('completeKeyRotation')).toHaveLength(0)
    await click(wrapper, 'Complete rotation')
    await clickInBody('Complete now')
    expect(page.called('completeKeyRotation')).toHaveLength(1)
    expect(notice(wrapper)).toBe('The next key signs now, and the one before is deleted.')
    expect(fingerprints(wrapper)).toEqual([['ACTIVE', '22:22']])
    expect(dialog()).toBeNull()
    await new Promise((resolve) => setTimeout(resolve))
    expect(document.activeElement).toBe(wrapper.get('h1').element)

    await click(wrapper, 'Start rotation')
    expect(fingerprints(wrapper)).toEqual([
      ['ACTIVE', '22:22'],
      ['NEXT', '33:33'],
    ])
    expect(dialog()).toBeNull()
  })

  test('are a card for each key on a phone, with its status, its fingerprint and the menu of the next key', async () => {
    const page = await adminOnPhone('/admin/signing-keys')
    page.answer('listSigningKeys', [ACTIVE, NEXT])
    const wrapper = await start(page)
    expect(wrapper.find('table').exists()).toBe(false)
    const cards = wrapper.findAll('li[data-testid="signing-key"]')
    expect(fingerprints(wrapper)).toEqual([
      ['ACTIVE', '11:11'],
      ['NEXT', '22:22'],
    ])
    expect(cards.map((it) => it.get('.badge').text())).toEqual([en('keys.ACTIVE'), en('keys.NEXT')])
    expect(cards.map((it) => it.findAll('button[aria-haspopup="menu"]').map((menu) => menu.attributes('aria-label')))).toEqual([[], [NEXT_MENU]])
  })

  test('the menu of the next key completes the rotation through the same confirmation', async () => {
    const page = await keys([[ACTIVE, NEXT], [{ ...NEXT, status: 'ACTIVE' }]])
    page.answer('completeKeyRotation', undefined)
    const wrapper = await start(page)
    expect(wrapper.findAll('[data-testid="signing-key"] button[aria-haspopup="menu"]').map((it) => it.attributes('aria-label'))).toEqual([
      NEXT_MENU,
    ])

    await chooseFrom(NEXT_MENU, 'Complete rotation')
    expect(dialog()?.textContent).toContain(en('keys.completeTitle'))
    await clickInBody('Complete now')
    expect(page.called('completeKeyRotation')).toHaveLength(1)
    expect(fingerprints(wrapper)).toEqual([['ACTIVE', '22:22']])
  })

  test('a rotation another admin started meanwhile is shown', async () => {
    const page = await keys([[ACTIVE], [ACTIVE, NEXT]])
    page.answer('startKeyRotation', refused(409))
    const wrapper = await start(page)
    await click(wrapper, 'Start rotation')
    expect(alert(wrapper)).toBe(en('refused.rotationInProgress'))
    expect(hasButton(wrapper, 'Complete rotation')).toBe(true)
  })

  test('an old login leads to a fresh one before the start', async () => {
    const page = await keys([[ACTIVE]])
    page.answer('startKeyRotation', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, 'Start rotation')
    expect(wrapper.get('[role="alert"] a').attributes('href')).toBe(freshLoginTo('/admin/signing-keys'))
    expect(fingerprints(wrapper)).toHaveLength(1)
  })

  test('a rotation another admin completed meanwhile closes the confirmation and is shown', async () => {
    const page = await keys([[ACTIVE, NEXT], [{ ...NEXT, status: 'ACTIVE' }]])
    page.answer('completeKeyRotation', refused(409))
    const wrapper = await start(page)
    await click(wrapper, 'Complete rotation')
    await clickInBody('Complete now')
    await settle()
    expect(dialog()).toBeNull()
    expect(alert(wrapper)).toBe(en('refused.noRotation'))
    expect(fingerprints(wrapper)).toEqual([['ACTIVE', '22:22']])
  })

  test('an old login leads to a fresh one before the completion, in the confirmation', async () => {
    const page = await keys([[ACTIVE, NEXT]])
    page.answer('completeKeyRotation', refused(403, 'reauthentication_required'))
    const wrapper = await start(page)
    await click(wrapper, 'Complete rotation')
    await clickInBody('Complete now')
    expect(dialog()?.querySelector('[role="alert"] a')?.getAttribute('href')).toBe(freshLoginTo('/admin/signing-keys'))
    expect(fingerprints(wrapper)).toHaveLength(2)
  })

  test('rotate on FREE as on every plan, with no Hub mark', async () => {
    const page = await keys([[ACTIVE], [ACTIVE, NEXT]], FREE)
    page.answer('startKeyRotation', 'k2')
    const wrapper = await start(page)
    expect(hubActions(wrapper)).toEqual([])
    await click(wrapper, 'Start rotation')
    expect(page.called('startKeyRotation')).toHaveLength(1)
    expect(hasButton(wrapper, 'Complete rotation')).toBe(true)
  })

  test('in Russian', async () => {
    const page = await adminIn('ru-RU', '/admin/signing-keys')
    page.answer('listSigningKeys', [ACTIVE, NEXT])
    const ru = textsIn('ru')
    const wrapper = await start(page)
    expect(wrapper.get('h1').text()).toBe(ru('nav.signingKeys'))
    expect(hasButton(wrapper, ru('keys.complete'))).toBe(true)
    expect(wrapper.text()).toContain(ru('keys.NEXT'))
  })
})
