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

/** The features the console has pages for; the others the API names are not built yet, so nothing shows them. */
export type ShownFeature = 'CONSOLE_USERS' | 'CUSTOM_POLICY' | 'CUSTOM_APPS'

/** Every feature of the API. A new one fails vue-tsc in [shownOf] until someone decides how to show it, then goes here too. */
export const FEATURES: readonly Feature[] = ['CONSOLE_USERS', 'CUSTOM_POLICY', 'CUSTOM_APPS', 'GROUPS', 'OUTBOUND_SCIM', 'DIRECTORY_IMPORT']

export function shownOf(feature: Feature): ShownFeature | null {
  switch (feature) {
    case 'CONSOLE_USERS':
    case 'CUSTOM_POLICY':
    case 'CUSTOM_APPS':
      return feature
    case 'GROUPS':
    case 'OUTBOUND_SCIM':
    case 'DIRECTORY_IMPORT':
      return null
  }
}

export const SHOWN_FEATURES: readonly ShownFeature[] = FEATURES.map(shownOf).filter((it) => it !== null)

/** What an admin is told instead of an action: a paid feature, the user limit, or a refusal for the plan that names no feature. */
export type Explanation = ShownFeature | 'user-limit' | 'feature-required'

/**
 * The API lets only `https:` and `mailto:` through, and the page checks again before putting the contact into an `href`, where a
 * `javascript:` link would run.
 */
export function salesLinkOf(contact: string | null | undefined): string | null {
  if (contact === null || contact === undefined) return null
  return contact.startsWith('https://') || contact.startsWith('mailto:') ? contact : null
}
