import type { AccountClient } from '@idp/api-client'
import { registerPasskey } from '@idp/ui'

/** When this browser was last offered a passkey, in milliseconds, see V14.3.3. */
export const OFFERED_KEY = 'idp:passkey-offered-at'

const REPEAT_AFTER = 30 * 24 * 60 * 60 * 1000

export interface PasskeyOffer {
  /** Whether this device can keep a passkey and was not asked for one lately. */
  due(): Promise<boolean>
  /** Adds a passkey of this device to the user who has just signed in. Returns the recovery codes that came with it, mostly none. */
  accept(): Promise<string[]>
  postpone(): void
}

export interface PasskeyOfferDependencies {
  account: Pick<AccountClient, 'beginPasskey' | 'addPasskey' | 'getSessions'>
  credentials: CredentialsContainer | null
  /** Whether the device itself has a fingerprint reader, a face scan or a screen lock that the browser can use. */
  verifiesUser: () => Promise<boolean>
  /** Reading `window.localStorage` throws where the browser blocks storage. */
  storage: () => Pick<Storage, 'getItem' | 'setItem'>
  now?: () => number
}

export function platformVerifiesUser(scope: typeof globalThis): Promise<boolean> {
  const api = scope.PublicKeyCredential as typeof PublicKeyCredential | undefined
  return api?.isUserVerifyingPlatformAuthenticatorAvailable?.() ?? Promise.resolve(false)
}

export function createPasskeyOffer({ account, credentials, verifiesUser, storage, now = Date.now }: PasskeyOfferDependencies): PasskeyOffer {
  /** Without storage nothing would remember a refusal, so the browser counts as asked and no login ends with the same question. */
  function askedLately(): boolean {
    try {
      const at = Number(storage().getItem(OFFERED_KEY) ?? 0)
      return now() - at < REPEAT_AFTER
    } catch {
      return true
    }
  }

  function postpone(): void {
    try {
      storage().setItem(OFFERED_KEY, String(now()))
    } catch {
      // The storage filled up or was blocked meanwhile: the next login asks again.
    }
  }

  async function due(): Promise<boolean> {
    if (credentials === null || askedLately()) return false
    try {
      return await verifiesUser()
    } catch {
      return false
    }
  }

  async function accept(): Promise<string[]> {
    if (credentials === null) return []
    const [options, { email }] = await Promise.all([account.beginPasskey(), account.getSessions()])
    let answer
    try {
      answer = await registerPasskey(credentials, options, email, 'platform')
    } catch (error) {
      if (!(error instanceof DOMException && error.name === 'InvalidStateError')) throw error
      // This device already keeps a passkey of the user, who signed in another way this time.
      postpone()
      return []
    }
    const { recoveryCodes } = await account.addPasskey(answer)
    postpone()
    return recoveryCodes
  }

  return { due, accept, postpone }
}
