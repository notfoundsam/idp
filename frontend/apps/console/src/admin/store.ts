import type { AdminClient, Entitlements, Feature } from '@idp/api-client'
import { defineStore } from 'pinia'

/**
 * What an admin is told on the page a change leads to, such as the users after an erasure, which the page takes once. And what the
 * plan of the organisation gives, read once per session: the operator changes it rarely, and a refusal for the plan reads it anew.
 */
export const useAdminStore = defineStore('admin', {
  state: () => ({
    notice: null as string | null,
    entitlements: null as Entitlements | null,
    entitlementsError: null as unknown,
    reading: null as Promise<void> | null,
  }),
  getters: {
    has: (state) => (feature: Feature) => state.entitlements?.features.includes(feature) ?? false,
  },
  actions: {
    take(): string | null {
      const notice = this.notice
      this.notice = null
      return notice
    },
    /**
     * Reads only once, unless [again]. A failed read anew keeps what was read before, which the API still checks on every call. A read
     * that a logout overtook is dropped.
     */
    loadEntitlements(admin: AdminClient, again = false): Promise<void> {
      if (this.reading !== null) return this.reading
      if (this.entitlements !== null && !again) return Promise.resolve()
      const reading: Promise<void> = admin
        .getEntitlements()
        .then(
          (read) => {
            if (this.reading !== reading) return
            this.entitlements = read
            this.entitlementsError = null
          },
          (error: unknown) => {
            if (this.reading === reading) this.entitlementsError = error
          },
        )
        .finally(() => {
          if (this.reading === reading) this.reading = null
        })
      this.reading = reading
      return reading
    },
  },
})
