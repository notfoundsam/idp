import { afterEach, describe, expect, test } from 'vitest'
import { pemOf } from '../certificates'
import {
  catalogChangeOf,
  CLOSED_HOURS,
  clickInDialog,
  clickTestId,
  dialogText,
  fill,
  inBody,
  operatorsWith,
  PRODUCT_ID,
  productOf,
  refused,
  requestOf,
  SESSION,
  SETTINGS,
  settle,
  signedInAt,
  submitForm,
  TENANT_ID,
  tenantOf,
} from '../testing'

afterEach(() => {
  document.body.replaceChildren()
})

const testIds = (testId: string) => inBody(`[data-testid="${testId}"]`)
const exists = (testId: string) => testIds(testId).length > 0
const textOf = (testId: string) => testIds(testId)[0]?.textContent ?? ''
const button = (testId: string) => inBody<HTMLButtonElement>(`[data-testid="${testId}"]`)[0]

async function check(testId: string) {
  inBody<HTMLInputElement>(`[data-testid="${testId}"]`)[0]?.click()
  await settle()
}

describe('the products', () => {
  test('are listed with their state, and the waiting changes first', async () => {
    const page = await signedInAt('/products')
    page.answer('listProducts', { products: [productOf(), productOf({ id: 'p2', settings: { ...SETTINGS, name: 'Board' }, suspendedAt: '2026-12-22T08:00:00Z' })] })
    page.answer('listCatalogChanges', {
      changes: [catalogChangeOf({ id: 'c1', status: 'APPROVED' }), catalogChangeOf({ id: 'c2', kind: 'REGISTER', from: null })],
    })
    await page.start()
    expect(testIds('product-row').map((it) => it.textContent?.includes('SUSPENDED'))).toEqual([false, true])
    expect(testIds('catalog-change-row').map((it) => it.dataset.status)).toEqual(['PENDING', 'APPROVED'])
    expect(textOf('catalog-change-row')).toContain('Register product')
    page.answer('getProduct', productOf())
    await clickTestId('product-link')
    expect(page.router.currentRoute.value.fullPath).toBe(`/products/${PRODUCT_ID}`)
  })

  test('a list that does not load says so', async () => {
    const page = await signedInAt('/products')
    page.answer('listProducts', refused(503))
    page.answer('listCatalogChanges', { changes: [] })
    await page.start()
    expect(textOf('products-problem')).toContain('went wrong')
  })
})

describe('a product', () => {
  test('is suspended at once after a confirmation that says whom it stops, outside the working hours too', async () => {
    const page = await signedInAt(`/products/${PRODUCT_ID}`, { hours: CLOSED_HOURS })
    page.answer('getProduct', productOf())
    page.answer('suspendProduct', 'empty')
    page.answer('getProduct', productOf({ suspendedAt: '2026-12-22T08:00:00Z' }))
    await page.start()
    expect(button('change-product')?.disabled).toBe(true)
    await clickTestId('suspend-product')
    expect(dialogText()).toContain('Nobody of any tenant signs in to Wiki')
    expect(page.called('suspendProduct')).toHaveLength(0)
    await clickInDialog('Suspend')
    expect(page.called('suspendProduct')[0]?.args).toEqual([PRODUCT_ID])
    expect(textOf('product-state')).toBe('SUSPENDED')
    expect(textOf('suspended-note')).toContain('2026-12-22 08:00 UTC')
    expect(exists('suspend-product')).toBe(false)
  })

  test('loses a key at once, and a refusal is shown in the confirmation', async () => {
    const page = await signedInAt(`/products/${PRODUCT_ID}`)
    page.answer('getProduct', productOf())
    page.answer('revokeProductKey', refused(404), 'empty')
    page.answer('getProduct', productOf({ keys: [] }))
    await page.start()
    await clickTestId('revoke-key')
    await clickInDialog('Revoke')
    expect(dialogText()).toContain('no longer exists')
    await clickInDialog('Revoke')
    expect(page.called('revokeProductKey')[1]?.args).toEqual([PRODUCT_ID, 'first-key'])
    expect(exists('no-keys')).toBe(true)
  })

  test('takes a new key through a change, and offers none beyond two', async () => {
    const page = await signedInAt(`/products/${PRODUCT_ID}`)
    page.answer('getProduct', productOf())
    page.answer('submitCatalogChange', refused(422), { id: 'c9' })
    page.answer('getCatalogChange', catalogChangeOf({ id: 'c9', kind: 'ADD_KEY', to: null, kid: 'second-key' }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    await clickTestId('add-key')
    fill('#public-key', ' PEM ')
    await submitForm('#key-form')
    expect(textOf('key-problem')).toContain('refused')
    await submitForm('#key-form')
    expect(page.called('submitCatalogChange')[1]?.args).toEqual([{ kind: 'ADD_KEY', productId: PRODUCT_ID, publicKey: 'PEM' }])
    expect(page.router.currentRoute.value.fullPath).toBe('/catalog-changes/c9')
    expect(textOf('change-kid')).toBe('second-key')
    expect(exists('settings')).toBe(false)

    document.body.replaceChildren()
    const full = await signedInAt(`/products/${PRODUCT_ID}`)
    full.answer('getProduct', productOf({ keys: ['a', 'b'].map((kid) => ({ kid, addedAt: '2026-12-20T08:00:00Z' })) }))
    await full.start()
    expect(exists('add-key')).toBe(false)
  })

  test('that does not exist says so', async () => {
    const page = await signedInAt('/products/nothing')
    page.answer('getProduct', refused(404))
    await page.start()
    expect(textOf('product-problem')).toContain('no longer exists')
  })
})

describe('the form of a product', () => {
  test('registers one with every setting and its first key', async () => {
    const page = await signedInAt('/products/new')
    page.answer('submitCatalogChange', { id: 'c1' })
    page.answer('getCatalogChange', catalogChangeOf({ id: 'c1', kind: 'REGISTER', productId: null, from: null, entityId: 'https://board.test' }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    fill('#name', ' Board ')
    fill('#entity-id', 'https://board.test')
    fill('#acs-url', 'https://board.test/acs')
    fill('#scim-url', ' https://board.test/scim/v2 ')
    await check('attribute-DISPLAY_NAME')
    fill('#signed-part', 'BOTH')
    fill('#certificates', `${pemOf('AAAA')}\n${pemOf('BBBB')}`)
    await check('requests-signed')
    fill('#public-key', 'PEM')
    await submitForm('[data-testid="product-form"]')
    expect(page.called('submitCatalogChange')[0]?.args).toEqual([
      {
        kind: 'REGISTER',
        entityId: 'https://board.test',
        publicKey: 'PEM',
        settings: {
          name: 'Board',
          acsUrl: 'https://board.test/acs',
          signingCertificates: ['AAAA', 'BBBB'],
          authnRequestsSigned: true,
          attributes: ['DISPLAY_NAME'],
          signedPart: 'BOTH',
          signatureAlgorithm: 'RSA_PSS_SHA256',
          scimUrl: 'https://board.test/scim/v2',
        },
      },
    ])
    expect(textOf('change-entity-id')).toBe('https://board.test')
  })

  test('is not sent with a certificate that is none', async () => {
    const page = await signedInAt('/products/new')
    await page.start()
    fill('#certificates', 'AAAA')
    await submitForm('[data-testid="product-form"]')
    expect(page.called('submitCatalogChange')).toHaveLength(0)
    expect(textOf('product-form')).toContain('Only certificates as PEM')
  })

  test('for other settings starts from those of now, and only a suspended product can run again', async () => {
    const page = await signedInAt(`/products/${PRODUCT_ID}/settings`)
    const settings = { ...SETTINGS, signingCertificates: ['AAAA'], scimUrl: 'https://wiki.test/scim' }
    page.answer('getProduct', productOf({ settings, suspendedAt: '2026-12-22T08:00:00Z' }))
    page.answer('submitCatalogChange', refused(409), { id: 'c1' })
    page.answer('getCatalogChange', catalogChangeOf({ id: 'c1', resume: true }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(inBody('#entity-id')).toHaveLength(0)
    fill('#acs-url', 'https://wiki.test/v2/acs')
    await check('resume-product')
    await submitForm('[data-testid="product-form"]')
    expect(textOf('submit-problem')).toContain('Someone changed this first')
    await submitForm('[data-testid="product-form"]')
    expect(page.called('submitCatalogChange')[1]?.args).toEqual([
      { kind: 'UPDATE', productId: PRODUCT_ID, settings: { ...settings, acsUrl: 'https://wiki.test/v2/acs' }, resume: true },
    ])
    expect(exists('change-resume')).toBe(true)

    document.body.replaceChildren()
    const running = await signedInAt(`/products/${PRODUCT_ID}/settings`)
    running.answer('getProduct', productOf())
    await running.start()
    expect(exists('resume-product')).toBe(false)
  })

  test('of a product that did not load cannot be sent, or it would ask for empty settings', async () => {
    const page = await signedInAt(`/products/${PRODUCT_ID}/settings`)
    page.answer('getProduct', refused(503))
    await page.start()
    expect(textOf('submit-problem')).toContain('went wrong')
    expect(button('submit-product')?.disabled).toBe(true)
  })
})

describe('a change of a product', () => {
  test('shows from and to with what differs marked, and certificates by their fingerprint', async () => {
    const page = await signedInAt('/catalog-changes/c1')
    page.answer('getCatalogChange', catalogChangeOf({ id: 'c1', to: { ...SETTINGS, acsUrl: 'https://evil.test/acs', signingCertificates: [btoa('abc')], scimUrl: 'https://evil.test/scim' } }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(textOf('settings-acs')).toContain('https://wiki.test/acs')
    expect(textOf('settings-acs')).toContain('https://evil.test/acs')
    expect(testIds('settings-acs')[0]?.className).toContain('differs')
    expect(textOf('settings-scim')).toContain('none')
    expect(textOf('settings-scim')).toContain('https://evil.test/scim')
    expect(testIds('settings-name')[0]?.className).not.toContain('differs')
    expect(textOf('settings-certificates')).toContain('BA:78:16:BF')
  })

  test('is approved into its schedule, then vetoed by anyone', async () => {
    const page = await signedInAt('/catalog-changes/c1')
    const scheduled = { id: 'c1', status: 'SCHEDULED' as const, effectiveAt: '2026-12-22T10:00:00Z' }
    page.answer('getCatalogChange', catalogChangeOf({ id: 'c1' }), catalogChangeOf(scheduled))
    page.answer('listOperators', operatorsWith(true))
    page.answer('approveCatalogChange', 'empty')
    page.answer('vetoCatalogChange', 'empty')
    page.answer(
      'getCatalogChange',
      catalogChangeOf({ ...scheduled, status: 'VETOED', vetoedBy: SESSION.id, vetoedByName: SESSION.displayName, vetoedAt: '2026-12-21T12:00:00Z', vetoReason: 'Not our address' }),
    )
    await page.start()
    await clickTestId('approve')
    expect(dialogText()).toContain('schedules the change')
    await clickInDialog('Approve')
    expect(textOf('change-effective')).toContain('2026-12-22 10:00 UTC')
    await clickTestId('veto')
    fill('#veto-reason', 'Not our address')
    await submitForm('#veto-form')
    expect(page.called('vetoCatalogChange')[0]?.args).toEqual(['c1', 'Not our address'])
    expect(textOf('change-veto-reason')).toBe('Not our address')
  })

  test('is rejected by others and withdrawn by its author', async () => {
    const page = await signedInAt('/catalog-changes/c1')
    page.answer('getCatalogChange', catalogChangeOf({ id: 'c1' }), catalogChangeOf({ id: 'c1', status: 'REJECTED', reason: 'No' }))
    page.answer('listOperators', operatorsWith(false))
    page.answer('rejectCatalogChange', 'empty')
    await page.start()
    expect(exists('approve')).toBe(false)
    await clickTestId('reject')
    fill('#reason', 'No')
    await submitForm('#reject-form')
    expect(textOf('change-reason')).toBe('No')

    document.body.replaceChildren()
    const own = await signedInAt('/catalog-changes/c2')
    own.answer('getCatalogChange', catalogChangeOf({ id: 'c2', author: SESSION.id }), catalogChangeOf({ id: 'c2', status: 'CANCELLED' }))
    own.answer('listOperators', operatorsWith(true))
    own.answer('cancelCatalogChange', 'empty')
    await own.start()
    await clickTestId('cancel')
    await clickInDialog('Withdraw')
    expect(textOf('change-status')).toBe('CANCELLED')
  })

  test('that does not exist says so', async () => {
    const page = await signedInAt('/catalog-changes/nothing')
    page.answer('getCatalogChange', refused(404))
    await page.start()
    expect(textOf('change-problem')).toContain('no longer exists')
  })
})

describe('the products of a tenant', () => {
  const held = { id: PRODUCT_ID, name: 'Wiki', state: 'CONFLICT' as const, suspended: false }

  test('show how far each is and what a conflict needs', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}`)
    page.answer('getTenant', tenantOf({ products: [held, { ...held, id: 'p2', name: 'Board', state: 'READY', suspended: true }] }))
    await page.start()
    expect(testIds('tenant-product').map((it) => it.textContent)).toEqual([expect.stringContaining('its admin removes'), expect.stringContaining('SUSPENDED')])
    expect(textOf('entitlements-products')).toContain('Wiki, Board')
  })

  test('are chosen in a request, a stopped one only by a tenant that holds it', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}/entitlements`)
    page.answer('listProducts', {
      products: [
        productOf({ suspendedAt: '2026-12-22T08:00:00Z' }),
        productOf({ id: 'p2', settings: { ...SETTINGS, name: 'Board' } }),
        productOf({ id: 'p3', settings: { ...SETTINGS, name: 'Chat' }, suspendedAt: '2026-12-22T08:00:00Z' }),
      ],
    })
    page.answer('getTenant', tenantOf({ products: [held] }))
    page.answer('requestTenantEntitlements', { id: 'r1' })
    page.answer('getRequest', requestOf({ id: 'r1' }))
    page.answer('listOperators', operatorsWith(true))
    await page.start()
    expect(inBody<HTMLInputElement>('[data-testid="product-Wiki"]')[0]).toMatchObject({ checked: true, disabled: false })
    expect(exists('no-product-chosen')).toBe(false)
    expect(inBody<HTMLInputElement>('[data-testid="product-Chat"]')[0]?.disabled).toBe(true)
    await check('product-Board')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenantEntitlements')[0]?.args[1]).toMatchObject({ products: [PRODUCT_ID, 'p2'] })
  })

  test('that nobody chose come with a warning, which stops no request', async () => {
    const page = await signedInAt('/requests/new')
    page.answer('listProducts', { products: [productOf()] })
    page.answer('requestTenant', { id: 'r1' })
    page.answer('getRequest', requestOf({ id: 'r1' }))
    await page.start()
    expect(textOf('no-product-chosen')).toContain('No product is chosen')
    await check('product-Wiki')
    expect(exists('no-product-chosen')).toBe(false)
    await check('product-Wiki')
    fill('#company', 'Acme Corp')
    fill('#contact', 'first@acme.test')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenant')[0]?.args[0]).toMatchObject({ products: [] })
  })

  test('that could not be read are left out of the request, so the tenant keeps them', async () => {
    const page = await signedInAt(`/tenants/${TENANT_ID}/entitlements`)
    page.answer('listProducts', refused(503))
    page.answer('getTenant', tenantOf({ products: [held] }))
    page.answer('requestTenantEntitlements', { id: 'r1' })
    page.answer('getRequest', requestOf({ id: 'r1' }))
    await page.start()
    expect(textOf('products-unknown')).toContain('keeps those it holds')
    await submitForm('[data-testid="tenant-request-form"]')
    expect(page.called('requestTenantEntitlements')[0]?.args[1]).not.toHaveProperty('products')
  })
})
