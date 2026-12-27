import { expect, test } from 'vitest'
import { certificatesIn, fingerprintOf, pemOf } from './certificates'

const FIRST = 'A'.repeat(70)

test('certificates are read from PEM, whatever stands between their lines', () => {
  expect(certificatesIn('')).toEqual([])
  expect(certificatesIn(`${pemOf(FIRST)}\r\n\n${pemOf('BBBB')}\n`)).toEqual([FIRST, 'BBBB'])
  expect(pemOf(FIRST).split('\n')).toHaveLength(4)
})

test('anything beside the certificates is refused', () => {
  expect(certificatesIn('BBBB')).toBeNull()
  expect(certificatesIn(`${pemOf('BBBB')} and more`)).toBeNull()
  expect(certificatesIn('-----BEGIN CERTIFICATE-----\nBBBB')).toBeNull()
})

test('a fingerprint is the SHA-256 of the DER', async () => {
  // printf 'abc' | sha256sum
  await expect(fingerprintOf(btoa('abc'))).resolves.toBe(
    'BA:78:16:BF:8F:01:CF:EA:41:41:40:DE:5D:AE:22:23:B0:03:61:A3:96:17:7A:9C:B4:10:FF:61:F2:00:15:AD',
  )
})
