import { loginOf, type AccountClient } from '@idp/api-client'
import { registerPasskey } from '@idp/ui'

export interface PasskeyOffer {
  /** Whether this device can keep a passkey. How often it is offered one is up to the server. */
  possible(): Promise<boolean>
  /** Adds a passkey of this device to the user who has just signed in. Returns the recovery codes that came with it, mostly none. */
  accept(): Promise<string[]>
}

export interface PasskeyOfferDependencies {
  account: Pick<AccountClient, 'beginPasskey' | 'addPasskey' | 'getSessions'>
  credentials: CredentialsContainer | null
  /** Whether the device itself has a fingerprint reader, a face scan or a screen lock that the browser can use. */
  verifiesUser: () => Promise<boolean>
}

export function platformVerifiesUser(scope: typeof globalThis): Promise<boolean> {
  const api = scope.PublicKeyCredential as typeof PublicKeyCredential | undefined
  return api?.isUserVerifyingPlatformAuthenticatorAvailable?.() ?? Promise.resolve(false)
}

export function createPasskeyOffer({ account, credentials, verifiesUser }: PasskeyOfferDependencies): PasskeyOffer {
  async function possible(): Promise<boolean> {
    if (credentials === null) return false
    try {
      return await verifiesUser()
    } catch {
      return false
    }
  }

  async function accept(): Promise<string[]> {
    if (credentials === null) return []
    const [options, sessions] = await Promise.all([account.beginPasskey(), account.getSessions()])
    let answer
    try {
      answer = await registerPasskey(credentials, options, loginOf(sessions), 'platform')
    } catch (error) {
      if (!(error instanceof DOMException && error.name === 'InvalidStateError')) throw error
      // This device already keeps a passkey of the user, who signed in another way this time.
      return []
    }
    return (await account.addPasskey(answer)).recoveryCodes
  }

  return { possible, accept }
}
