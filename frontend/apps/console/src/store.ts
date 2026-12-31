import { defineStore, type Pinia } from 'pinia'

export type SignedOut = 'done' | 'unconfirmed'

/** What a user changes to sign in, each in a section of its own. */
export type ChangedFactor = 'totp' | 'passkeys' | 'recoveryCodes'

/** What the console keeps between pages: codes shown once, and what the user is offered after a change. */
export const useAccountStore = defineStore('account', {
  state: () => ({
    recoveryCodes: [] as string[],
    /** The section where a factor changed last: it offers to end the other sessions, beside the change. */
    changedFactor: null as ChangedFactor | null,
    sessionsEnded: false,
    signedOut: null as SignedOut | null,
  }),
  actions: {
    factorChanged(factor: ChangedFactor, recoveryCodes: string[] = []) {
      if (recoveryCodes.length > 0) this.recoveryCodes = recoveryCodes
      this.changedFactor = factor
      this.sessionsEnded = false
    },
  },
})

/** Every store goes back to its first state, so nothing of the account stays in memory after a logout. */
export function resettable(pinia: Pinia): () => void {
  const stores = new Set<{ $reset(): void }>()
  pinia.use(({ store }) => {
    stores.add(store)
  })
  return () => {
    for (const store of stores) store.$reset()
  }
}
