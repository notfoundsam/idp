import { inject, onScopeDispose, readonly, ref, type InjectionKey, type Ref } from 'vue'

export type MediaQuery = Pick<MediaQueryList, 'matches' | 'addEventListener' | 'removeEventListener'>

export type MatchMedia = (query: string) => MediaQuery

/** Lets an app or a test answer media queries in place of `window.matchMedia`. */
export const MATCH_MEDIA: InjectionKey<MatchMedia> = Symbol('matchMedia')

/** Whether [query] matches now; it follows the changes of the viewport while the component lives. */
export function useMediaQuery(query: string): Readonly<Ref<boolean>> {
  const media = inject(MATCH_MEDIA, (it: string) => window.matchMedia(it))(query)
  const matches = ref(media.matches)
  const changed = (event: MediaQueryListEvent) => (matches.value = event.matches)
  media.addEventListener('change', changed)
  onScopeDispose(() => media.removeEventListener('change', changed))
  return readonly(matches)
}

/** The breakpoint from which a list shows as a table and a dialog in the middle of the screen, the 640px of the stylesheets. */
export const WIDE = '(min-width: 640px)'

/** The breakpoint from which the navigation of the console stays beside the page, the 1024px of the stylesheets. */
export const SIDEBAR = '(min-width: 1024px)'
