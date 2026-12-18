import { UI_TEXTS, useI18n } from '@idp/ui'

/** Formats a time of the API in the language of the page, which a render reads anew. */
export function useDates(): (iso: string) => string {
  const { d } = useI18n(UI_TEXTS)
  return (iso) => d(iso)
}
