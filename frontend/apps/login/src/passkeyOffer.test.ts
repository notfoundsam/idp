import { describe, expect, test } from 'vitest'
import { createPasskeyOffer, platformVerifiesUser, type PasskeyOfferDependencies } from './passkeyOffer'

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

const EMAIL = { email: 'alice@acme.test', username: null }

function setup(
  changes: Partial<PasskeyOfferDependencies> = {},
  create?: () => Promise<unknown>,
  logins: { email: string | null; username: string | null } = EMAIL,
) {
  const added: unknown[] = []
  const asked: CredentialCreationOptions[] = []
  const buffer = (value: number) => new Uint8Array([value]).buffer
  const made = async () => ({ type: 'public-key', rawId: buffer(1), response: { attestationObject: buffer(7), clientDataJSON: buffer(8) } })
  const offer = createPasskeyOffer({
    account: {
      beginPasskey: async () => OPTIONS,
      getSessions: async () => ({ ...logins, role: 'USER', sessions: [] }),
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
    ...changes,
  })
  return { offer, added, asked }
}

describe('when a passkey may be offered', () => {
  test('on a device that verifies its user', async () => {
    expect(await setup().offer.possible()).toBe(true)
  })

  test('not without passkeys in the browser, nor without a lock on the device', async () => {
    expect(await setup({ credentials: null }).offer.possible()).toBe(false)
    expect(await setup({ verifiesUser: async () => false }).offer.possible()).toBe(false)
    expect(await setup({ verifiesUser: () => Promise.reject(new Error('blocked')) }).offer.possible()).toBe(false)
  })
})

describe('adding the passkey', () => {
  test('asks for one of this device under the email of the user and stores it', async () => {
    const { offer, added, asked } = setup()
    expect(await offer.accept()).toEqual(['aaaa-bbbb'])
    expect(asked[0]?.publicKey?.authenticatorSelection?.authenticatorAttachment).toBe('platform')
    expect(asked[0]?.publicKey?.user.name).toBe('alice@acme.test')
    expect(added).toEqual([{ attestationObject: 'Bw', clientDataJson: 'CA' }])
  })

  test('names it by the username of a user without an email', async () => {
    const { offer, asked } = setup({}, undefined, { email: null, username: '0042' })
    await offer.accept()
    expect(asked[0]?.publicKey?.user.name).toBe('0042')
  })

  test('a device that already has one adds nothing', async () => {
    const { offer, added } = setup({}, () => Promise.reject(new DOMException('Registered', 'InvalidStateError')))
    expect(await offer.accept()).toEqual([])
    expect(added).toEqual([])
  })

  test('a cancelled one fails, so the page can offer another try', async () => {
    const { offer } = setup({}, () => Promise.reject(new DOMException('Cancelled', 'NotAllowedError')))
    await expect(offer.accept()).rejects.toThrow(DOMException)
  })
})

test('a browser without passkeys has no authenticator of its own', async () => {
  expect(await platformVerifiesUser({} as typeof globalThis)).toBe(false)
  const scope = { PublicKeyCredential: { isUserVerifyingPlatformAuthenticatorAvailable: async () => true } }
  expect(await platformVerifiesUser(scope as unknown as typeof globalThis)).toBe(true)
})
