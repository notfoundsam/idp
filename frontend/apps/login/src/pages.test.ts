import { describe, expect, test } from 'vitest'
import { pageAt, refusalOf, returnAddressOf, takeToken } from './pages'

function address(hash: string, pathname = '/invite', search = '') {
  const replaced: string[] = []
  return {
    replaced,
    location: { hash, pathname, search },
    history: { state: { kept: true }, replaceState: (_: unknown, __: string, url: string) => replaced.push(url) },
  }
}

describe('pages', () => {
  test('each link of a mail or a QR code opens its own page', () => {
    expect(pageAt('/invite')).toBe('invite')
    expect(pageAt('/reset-password')).toBe('reset-password')
    expect(pageAt('/confirm-email')).toBe('confirm-email')
    expect(pageAt('/add-device')).toBe('add-device')
    expect(pageAt('/login/forgot-password')).toBe('forgot-password')
  })

  test('a login that got no further opens the page that says so', () => {
    expect(pageAt('/login/no-access')).toBe('no-access')
    expect(pageAt('/login/failed')).toBe('failed')
  })

  test('any other path of the app is the login', () => {
    expect(pageAt('/login/')).toBe('login')
    expect(pageAt('/login/any/path')).toBe('login')
    expect(pageAt('/invite/')).toBe('login')
  })
})

describe('the page of the console to lead back to', () => {
  const asked = (page: string) => returnAddressOf(`?reauthenticate&return=${encodeURIComponent(page)}`)

  test('keeps its filters and its section', () => {
    expect(asked('/console/security#recovery-codes')).toBe('/console/security#recovery-codes')
    expect(asked('/console/admin/users?status=BLOCKED&page=2')).toBe('/console/admin/users?status=BLOCKED&page=2')
    expect(returnAddressOf('?reauthenticate')).toBeNull()
  })

  test.each([
    'https://evil.test/console/',
    '//evil.test/console/',
    '/\\evil.test/console/',
    '/console',
    '/console.evil.test/',
    '/console/../api/account/logout',
    '/console/%2e%2e/saml/sso',
    '/console/..\\login/',
    ['java', 'script:alert(1)'].join(''),
    '',
  ])('is none for %s, which is no page of this console', (page) => {
    expect(asked(page)).toBeNull()
  })

  test('stays on this host whatever follows the path', () => {
    expect(asked('/console//evil.test/')).toBe('/console//evil.test/')
    expect(new URL(asked('/console/\\evil.test') ?? '', 'https://acme.idp.test').host).toBe('acme.idp.test')
  })
})

describe('the refusal in an address', () => {
  const application = '3f1c9a52-6b0d-4e8a-9c47-1d2e5f8a7b36'

  test('is read as the IdP writes it', () => {
    expect(refusalOf(`?application=${application}&reference=K7QM-3XRD&at=1800000000`)).toEqual({
      application,
      reference: 'K7QM-3XRD',
      at: '2027-01-15T08:00:00.000Z',
    })
  })

  test('loses every part that has another shape, so nobody puts words of their own on the page', () => {
    const none = { application: null, reference: null, at: null }
    expect(refusalOf('')).toEqual(none)
    expect(refusalOf('?application=../../account/logout&reference=Call%20555-0100&at=soon')).toEqual(none)
    expect(refusalOf(`?application=${application}x&reference=K7QM-3XRD%0Acall&at=18000000001`)).toEqual(none)
  })
})

describe('tokens from mails', () => {
  test('the token is read from the fragment and the fragment leaves the address', () => {
    const at = address('#token=abc-DEF_123', '/invite', '?lang=en')
    expect(takeToken(at)).toBe('abc-DEF_123')
    expect(at.replaced).toEqual(['/invite?lang=en'])
  })

  test('a fragment without a token is dropped all the same', () => {
    const at = address('#other=1')
    expect(takeToken(at)).toBeNull()
    expect(at.replaced).toEqual(['/invite'])
  })

  test('an empty token counts as none', () => {
    expect(takeToken(address('#token='))).toBeNull()
  })

  test('an address without a fragment is left as it is', () => {
    const at = address('')
    expect(takeToken(at)).toBeNull()
    expect(at.replaced).toEqual([])
  })
})
