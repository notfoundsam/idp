export const ENROL_PATH = '/enrol'

export type Page = 'home' | 'enrol'

/** `ops` serves this app at every path outside `/api/`, and the mailed link leads to [ENROL_PATH]. */
export function pageAt(pathname: string): Page {
  return pathname === ENROL_PATH ? 'enrol' : 'home'
}

export interface Address {
  location: { hash: string; pathname: string; search: string }
  history: { state: unknown; replaceState(data: unknown, unused: string, url: string): void }
}

/**
 * The mail keeps its token in the fragment, which no request carries. The page drops the fragment before it calls the API, so the
 * token is not left in the address bar, the history or a bookmark.
 */
export function takeToken({ location, history }: Address): string | null {
  const { hash, pathname, search } = location
  if (hash === '') return null
  history.replaceState(history.state, '', pathname + search)
  const token = new URLSearchParams(hash.slice(1)).get('token')
  return token === null || token === '' ? null : token
}
