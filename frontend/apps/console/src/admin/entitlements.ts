import type { Feature } from '@idp/api-client'
import { useQuery } from '@tanstack/vue-query'
import { computed, type Ref } from 'vue'
import { useConsole } from '../context'

export const ENTITLEMENTS = ['admin', 'entitlements'] as const

/** As long as the API caches a tenant: a page entered or focused after that reads a plan the operator changed. */
const FRESH_MS = 30_000

/**
 * Only shows and hides: the API checks the plan on every call. A failed read anew keeps what was read before. A failed first read is
 * read again only on request: a page mounted while it is read again would read it again itself, and so on without end.
 */
export function useEntitlements(enabled: Ref<boolean> | boolean = true) {
  const { admin } = useConsole()
  return useQuery({ queryKey: ENTITLEMENTS, queryFn: () => admin.getEntitlements(), staleTime: FRESH_MS, retryOnMount: false, enabled })
}

/** False while the entitlements are unknown, so a page shows only what every plan may do. */
export function useFeature(feature: Feature) {
  const entitlements = useEntitlements()
  return computed(() => entitlements.data.value?.features.includes(feature) ?? false)
}
