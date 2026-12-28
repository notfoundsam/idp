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

/**
 * Whether the console shows each feature of the API: those with pages, and `CUSTOM_SUBDOMAIN`, which the Plan page lists although an
 * operator sets the address. A feature without pages yet is `false`, so nothing shows it. A new one fails vue-tsc here until someone
 * decides how to show it.
 */
const SHOWN = {
  CONSOLE_USERS: true,
  CUSTOM_POLICY: true,
  CUSTOM_APPS: true,
  GROUPS: true,
  OUTBOUND_SCIM: true,
  DIRECTORY_IMPORT: true,
  CUSTOM_SUBDOMAIN: true,
} as const satisfies { readonly [F in Feature]: boolean }

export type ShownFeature = { [F in Feature]: (typeof SHOWN)[F] extends true ? F : never }[Feature]

const isShown = (feature: Feature): feature is ShownFeature => SHOWN[feature]

export const SHOWN_FEATURES: readonly ShownFeature[] = (Object.keys(SHOWN) as Feature[]).filter(isShown)

/**
 * What an admin is told instead of an action: a paid feature, the user limit, or a refusal for the plan. The API names the feature it
 * refused, but the client keeps only the code of an error, so a refusal reads the same for every feature.
 */
export type Explanation = ShownFeature | 'user-limit' | 'feature-required'

/**
 * The API lets only `https:` and `mailto:` through, and the page checks again before putting the contact into an `href`, where a
 * `javascript:` link would run.
 */
export function salesLinkOf(contact: string | null | undefined): string | null {
  if (contact === null || contact === undefined) return null
  return contact.startsWith('https://') || contact.startsWith('mailto:') ? contact : null
}
