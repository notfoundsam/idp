import { ApiError, type OpsClient, type OpsSession } from '@idp/api-client'
import { registerPasskey, signInWithPasskey } from '@idp/ui'

const LABEL_LENGTH = 80

/** The passkey ceremonies of `ops` over its client, with the credentials of the browser, or none where it has no passkeys. */
export function createOps(client: OpsClient, credentials: CredentialsContainer | null) {
  function passkeys(): CredentialsContainer {
    if (credentials === null) throw new PasskeysUnsupported()
    return credentials
  }

  return {
    client,
    supportsPasskeys: credentials !== null,

    /** Usernameless: the browser offers the passkeys it holds for the host of `ops`. */
    async logIn(): Promise<OpsSession> {
      const credentials = passkeys()
      return client.login(await signInWithPasskey(credentials, await client.loginOptions()))
    },

    /** The passkey is named after the address of the operator, which the options carry, and labelled with [label] if one is given. */
    async enrol(token: string, label: string): Promise<void> {
      const credentials = passkeys()
      const options = await client.enrolmentOptions(token)
      const attestation = await registerPasskey(credentials, options, options.name)
      const trimmed = label.trim().slice(0, LABEL_LENGTH)
      await client.enrol({ token, ...attestation, label: trimmed === '' ? null : trimmed })
    },
  }
}

export type Ops = ReturnType<typeof createOps>

export class PasskeysUnsupported extends Error {
  constructor() {
    super('This browser has no passkeys')
    this.name = 'PasskeysUnsupported'
  }
}

export type Action = 'login' | 'enrol'

/** What a failed login or enrolment means to the operator. */
export function problemOf(error: unknown, action: Action): string {
  if (error instanceof PasskeysUnsupported) return 'This browser has no passkeys. Use a browser that supports them.'
  if (error instanceof DOMException) return 'The passkey was not used. Try again.'
  if (!(error instanceof ApiError)) return 'ops cannot be reached. Check the connection and try again.'
  if (error.status === 422) {
    return action === 'login'
      ? 'This passkey does not log in to ops. Use a passkey of an operator who can log in.'
      : 'This link no longer works. It was used already, or it expired. Ask for a new enrolment.'
  }
  if (error.status === 401) return 'The session ended. Try again.'
  return 'Something went wrong. Try again.'
}
