import { ApiError, Release, type Client, type Flow } from '@idp/api-client'
import { createI18n } from '@idp/ui'
import { reactive } from 'vue'
import { createLogin } from './login'
import type { PasskeyOffer } from './passkeyOffer'

export const FLOW_ID = '3f0c2b4e-8a51-4c8e-b8a4-5d0f9e7b1a20'

export const flowAt = (step: string, factors: Flow['factors'] = []): Flow => ({ id: FLOW_ID, step: step as Flow['step'], factors })

export const refused = (status: number, retryAfter: number | null = null, error: string | null = null) => new ApiError(status, retryAfter, error)

type Answer<T> = T | ApiError | Error

/** A client whose every operation answers from a queue the test fills, and which records what it was asked. */
export function scriptedClient() {
  const answers = new Map<string, Answer<unknown>[]>()
  const calls: { operation: string; args: unknown[] }[] = []

  function answer(operation: keyof Client, ...values: Answer<unknown>[]) {
    answers.set(operation, [...(answers.get(operation) ?? []), ...values])
  }

  const client = new Proxy({} as Client, {
    get: (_, operation: string) =>
      async (...args: unknown[]) => {
        calls.push({ operation, args })
        const queue = answers.get(operation) ?? []
        const next = queue.shift()
        if (next === undefined) throw new Error(`No answer for ${operation}`)
        if (next instanceof Error) throw next
        return next
      },
  })
  return { client, answer, calls }
}

/** The i18n of production in English, with local storage of its own, so a language picked in one test does not reach the next. */
export function testI18n(languages: readonly string[] = ['en-US']) {
  const stored = new Map<string, string>()
  const storage = {
    getItem: (key: string) => stored.get(key) ?? null,
    setItem: (key: string, value: string) => void stored.set(key, value),
  }
  return Object.assign(createI18n({ languages, storage: () => storage }, { strict: true }), { stored })
}

export function fakeNavigation(search = '') {
  const navigation = {
    search,
    assigned: [] as string[],
    replaced: null as string | null,
    assign: (url: string) => navigation.assigned.push(url),
    replace: (url: string) => {
      navigation.replaced = url
    },
  }
  return navigation
}

/** What the browser answers when a passkey signs somebody in: one of this device, or one of a phone. */
export function passkeyCredentials(attachment: AuthenticatorAttachment = 'platform'): CredentialsContainer {
  const buffer = (...values: number[]) => new Uint8Array(values).buffer
  return {
    get: async () => ({
      type: 'public-key',
      rawId: buffer(1),
      authenticatorAttachment: attachment,
      response: { userHandle: buffer(2), authenticatorData: buffer(3), clientDataJSON: buffer(4), signature: buffer(5) },
    }),
  } as unknown as CredentialsContainer
}

/** An offer on a device that can keep a passkey or not, as the test says, which answers with [accepted]. */
export function fakeOffer(possible = false) {
  const offer = {
    accepted: [] as string[] | Error,
    calls: [] as string[],
    possible: async () => {
      offer.calls.push('possible')
      return possible
    },
    accept: async () => {
      offer.calls.push('accept')
      if (offer.accepted instanceof Error) throw offer.accepted
      return offer.accepted
    },
  }
  return offer satisfies PasskeyOffer
}

/** What the account API answers to a confirmation, and the ids it got. */
export function fakeAccount() {
  const account = {
    confirmed: [] as string[][],
    answer: async (): Promise<undefined> => undefined,
    confirmNotices: (ids: string[]) => {
      account.confirmed.push(ids)
      return account.answer()
    },
  }
  return account
}

export function loginWith(options: { search?: string; version?: string; reloads?: boolean; canKeepPasskey?: boolean } = {}) {
  const scripted = scriptedClient()
  const release = reactive(new Release(options.version ?? '1.0.0'))
  const navigation = fakeNavigation(options.search)
  const reloads = { count: 0 }
  const offer = fakeOffer(options.canKeepPasskey)
  const account = fakeAccount()
  const login = createLogin({
    client: scripted.client,
    release,
    navigation,
    offer,
    account,
    reload: () => {
      if (options.reloads === false) return false
      reloads.count++
      return true
    },
  })
  return { ...scripted, release, navigation, reloads, offer, account, login }
}
