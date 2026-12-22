import { describe, expect, test } from 'vitest'
import { pageAt, takeToken, type Address } from './address'

function address(hash: string, pathname = '/enrol', search = '') {
  const replaced: string[] = []
  const at: Address = {
    location: { hash, pathname, search },
    history: { state: { kept: true }, replaceState: (_data, _unused, url) => void replaced.push(url) },
  }
  return { at, replaced }
}

describe('the address', () => {
  test('the mailed link opens the enrolment, every other path the home page', () => {
    expect(pageAt('/enrol')).toBe('enrol')
    expect(pageAt('/')).toBe('home')
    expect(pageAt('/operators')).toBe('home')
    expect(pageAt('/enrol/')).toBe('home')
  })

  test('the token comes from the fragment, which leaves the address bar before any call', () => {
    const { at, replaced } = address('#token=abc_-123', '/enrol', '?x=1')
    expect(takeToken(at)).toBe('abc_-123')
    expect(replaced).toEqual(['/enrol?x=1'])
  })

  test('a fragment without a token gives none, and is dropped as well', () => {
    const empty = address('#token=')
    expect(takeToken(empty.at)).toBeNull()
    expect(empty.replaced).toEqual(['/enrol'])
    expect(takeToken(address('#other=1').at)).toBeNull()
  })

  test('without a fragment the address stays as it is', () => {
    const { at, replaced } = address('')
    expect(takeToken(at)).toBeNull()
    expect(replaced).toEqual([])
  })
})
