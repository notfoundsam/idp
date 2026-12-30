import { describe, expect, test } from 'vitest'
import { createPasskeyOffer, OFFERED_KEY, platformVerifiesUser, type PasskeyOfferDependencies } from './passkeyOffer'

const NOW = 1_800_000_000_000
const DAY = 24 * 60 * 60 * 1000

const OPTIONS = {
  challenge: 'AQID',
  rpId: 'acme.idp.test',
  userHandle: 'CQ',
  algorithms: [-7],
  excludeCredentials: ['Cg'],
  residentKey: 'required',
  userVerification: 'required',
  attestation: 'none',
}

function setup(changes: Partial<PasskeyOfferDependencies> = {}, create?: () => Promise<unknown>) {
  const stored = new Map<string, string>()
  const added: unknown[] = []
  const asked: CredentialCreationOptions[] = []
  const buffer = (value: number) => new Uint8Array([value]).buffer
  const made = async () => ({ type: 'public-key', rawId: buffer(1), response: { attestationObject: buffer(7), clientDataJSON: buffer(8) } })
  const offer = createPasskeyOffer({
    account: {
      beginPasskey: async () => OPTIONS,
      getSessions: async () => ({ email: 'alice@acme.test', role: 'USER', sessions: [] }),
      addPasskey: async (answer) => {
        added.push(answer)
        return { recoveryCodes: ['aaaa-bbbb'] }
      },
    },
    credentials: {
      create: (options: CredentialCreationOptions) => {
        asked.push(options)
        return (create ?? made)()
      },
    } as unknown as CredentialsContainer,
    verifiesUser: async () => true,
    storage: () => ({ getItem: (key) => stored.get(key) ?? null, setItem: (key, value) => void stored.set(key, value) }),
    now: () => NOW,
    ...changes,
  })
  return { offer, stored, added, asked }
}

describe('when a passkey is offered', () => {
  test('on a device that verifies its user and was never asked', async () => {
    expect(await setup().offer.due()).toBe(true)
  })

  test('not without passkeys in the browser, nor without a lock on the device', async () => {
    expect(await setup({ credentials: null }).offer.due()).toBe(false)
    expect(await setup({ verifiesUser: async () => false }).offer.due()).toBe(false)
    expect(await setup({ verifiesUser: () => Promise.reject(new Error('blocked')) }).offer.due()).toBe(false)
  })

  test('again only 30 days after it was declined', async () => {
    const { offer, stored } = setup()
    offer.postpone()
    expect(stored.get(OFFERED_KEY)).toBe(String(NOW))
    expect(await offer.due()).toBe(false)
    stored.set(OFFERED_KEY, String(NOW - 30 * DAY + 1))
    expect(await offer.due()).toBe(false)
    stored.set(OFFERED_KEY, String(NOW - 30 * DAY))
    expect(await offer.due()).toBe(true)
  })

  test('never where the browser blocks storage, which could not remember the answer', async () => {
    const { offer } = setup({
      storage: () => {
        throw new DOMException('Blocked', 'SecurityError')
      },
    })
    expect(await offer.due()).toBe(false)
    expect(() => offer.postpone()).not.toThrow()
  })
})

describe('adding the passkey', () => {
  test('asks for one of this device under the email of the user, stores it and asks no more', async () => {
    const { offer, stored, added, asked } = setup()
    expect(await offer.accept()).toEqual(['aaaa-bbbb'])
    expect(asked[0]?.publicKey?.authenticatorSelection?.authenticatorAttachment).toBe('platform')
    expect(asked[0]?.publicKey?.user.name).toBe('alice@acme.test')
    expect(added).toEqual([{ attestationObject: 'Bw', clientDataJson: 'CA' }])
    expect(stored.has(OFFERED_KEY)).toBe(true)
  })

  test('a device that already has one adds nothing and asks no more', async () => {
    const { offer, stored, added } = setup({}, () => Promise.reject(new DOMException('Registered', 'InvalidStateError')))
    expect(await offer.accept()).toEqual([])
    expect(added).toEqual([])
    expect(stored.has(OFFERED_KEY)).toBe(true)
  })

  test('a cancelled one fails and may be tried again', async () => {
    const { offer, stored } = setup({}, () => Promise.reject(new DOMException('Cancelled', 'NotAllowedError')))
    await expect(offer.accept()).rejects.toThrow(DOMException)
    expect(stored.has(OFFERED_KEY)).toBe(false)
  })
})

test('a browser without passkeys has no authenticator of its own', async () => {
  expect(await platformVerifiesUser({} as typeof globalThis)).toBe(false)
  const scope = { PublicKeyCredential: { isUserVerifyingPlatformAuthenticatorAvailable: async () => true } }
  expect(await platformVerifiesUser(scope as unknown as typeof globalThis)).toBe(true)
})
