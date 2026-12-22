import { ApiError, type OpsClient } from '@idp/api-client'
import { createOps } from './api'

const bytes = (...values: number[]) => new Uint8Array(values).buffer

export const SESSION = { id: '0b4f3c1e-7a52-4d9e-9a3c-5f0e2d8b6a41', displayName: 'Olga Operator' }

export const LOGIN_OPTIONS = { challenge: 'AQID', rpId: 'ops.idp.test', userVerification: 'required' as const }

export const ENROLMENT_OPTIONS = {
  challenge: 'AQID',
  rpId: 'ops.idp.test',
  userHandle: 'BAU',
  name: 'olga@ops.test',
  displayName: 'Olga Operator',
  algorithms: [-7],
  excludeCredentials: [],
  residentKey: 'required' as const,
  userVerification: 'required' as const,
  attestation: 'none' as const,
}

export const refused = (status: number) => new ApiError(status, null)

type Answer = unknown

/** A client of `ops` whose every operation answers from a queue the test fills, and which records what it was asked. */
export function scriptedClient() {
  const answers = new Map<string, Answer[]>()
  const calls: { operation: string; args: unknown[] }[] = []

  function answer(operation: keyof OpsClient, ...values: Answer[]) {
    answers.set(operation, [...(answers.get(operation) ?? []), ...values])
  }

  const client = new Proxy({} as OpsClient, {
    get: (_, operation: string) =>
      async (...args: unknown[]) => {
        calls.push({ operation, args })
        const next = (answers.get(operation) ?? []).shift()
        if (next === undefined) throw new Error(`No answer for ${operation}`)
        if (next instanceof Error) throw next
        return next === 'empty' ? undefined : next
      },
  })
  return { client, answer, calls }
}

/** A platform authenticator that answers every ceremony at once and records what it was asked, or refuses as a cancelled prompt. */
export function fakeCredentials(options: { cancel?: boolean } = {}) {
  const asked: { get: CredentialRequestOptions[]; create: CredentialCreationOptions[] } = { get: [], create: [] }
  const credentials = {
    get: async (request: CredentialRequestOptions) => {
      asked.get.push(request)
      if (options.cancel) throw new DOMException('The prompt was dismissed', 'NotAllowedError')
      return {
        type: 'public-key',
        rawId: bytes(1, 2),
        response: { userHandle: bytes(3), authenticatorData: bytes(4), clientDataJSON: bytes(5), signature: bytes(6) },
      }
    },
    create: async (request: CredentialCreationOptions) => {
      asked.create.push(request)
      if (options.cancel) throw new DOMException('The prompt was dismissed', 'NotAllowedError')
      return { type: 'public-key', rawId: bytes(1), response: { attestationObject: bytes(7), clientDataJSON: bytes(8) } }
    },
  } as unknown as CredentialsContainer
  return { credentials, asked }
}

export function opsWith(credentials: CredentialsContainer | null = fakeCredentials().credentials) {
  const scripted = scriptedClient()
  return { ...scripted, ops: createOps(scripted.client, credentials) }
}
