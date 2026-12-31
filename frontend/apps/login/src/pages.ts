export const LOGIN_PATH = '/login/'
export const FORGOT_PASSWORD_PATH = '/login/forgot-password'
export const ADD_DEVICE_PATH = '/add-device'
/** Where a signed-in user changes the password and removes a passkey. */
export const SIGN_IN_METHODS_PATH = '/console/security'
/** Where a signed-in user without an email adds one. */
export const ADD_EMAIL_PATH = '/console/security#email'

const CONSOLE_PATH = '/console/'

/**
 * Where the console asked to lead back to. Anyone can write such an address, so only a page of the console of this very host counts, and
 * the login never sends a user elsewhere.
 */
export function returnAddressOf(search: string): string | null {
  const asked = new URLSearchParams(search).get('return')
  if (asked === null || !asked.startsWith(CONSOLE_PATH)) return null
  const { pathname, search: query, hash } = new URL(asked, 'https://console.invalid')
  return pathname.startsWith(CONSOLE_PATH) ? pathname + query + hash : null
}

export type Page = 'login' | 'forgot-password' | 'invite' | 'reset-password' | 'confirm-email' | 'add-device' | 'no-access' | 'failed'

const PAGES: ReadonlyMap<string, Page> = new Map<string, Page>([
  [FORGOT_PASSWORD_PATH, 'forgot-password'],
  ['/login/no-access', 'no-access'],
  ['/login/failed', 'failed'],
  ['/invite', 'invite'],
  ['/reset-password', 'reset-password'],
  ['/confirm-email', 'confirm-email'],
  [ADD_DEVICE_PATH, 'add-device'],
])

/** The links in mails and in the QR code of a new device lead to paths outside `/login/`, and nginx serves this app there too. */
export function pageAt(pathname: string): Page {
  return PAGES.get(pathname) ?? 'login'
}

/** What the IdP says about a login that got no further. Anyone can write such an address, so a part of another shape is left out. */
export interface Refusal {
  application: string | null
  reference: string | null
  at: string | null
  /** The service lets nobody in without an email address, and the user has none. */
  needsEmail: boolean
}

export function refusalOf(search: string): Refusal {
  const query = new URLSearchParams(search)
  const taken = (name: string, shape: RegExp) => {
    const value = query.get(name) ?? ''
    return shape.test(value) ? value : null
  }
  const at = taken('at', /^\d{10}$/)
  return {
    application: taken('application', /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/),
    reference: taken('reference', /^[2-9A-Z]{4}-[2-9A-Z]{4}$/),
    at: at === null ? null : new Date(Number(at) * 1000).toISOString(),
    needsEmail: query.get('reason') === 'email',
  }
}

export interface Address {
  location: { hash: string; pathname: string; search: string }
  history: { state: unknown; replaceState(data: unknown, unused: string, url: string): void }
}

/** The shape of a `Username` in the backend. */
const USERNAME = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/

export interface Link {
  token: string | null
  /** Whom the link says it is for. Whoever made the link wrote it, so it is only shown and never sent. */
  username: string | null
}

/** The part of the window that [reloadOnNewLink] uses. */
export interface LinkWindow {
  location: { hash: string; reload(): void }
  addEventListener(type: 'hashchange', listener: () => void): void
}

/**
 * A link that is pasted into a tab on the same path changes only the fragment and loads nothing, so the page would go on with the token of
 * the link before and leave the new one in the address. The reload takes the new one with [takeLink].
 */
export function reloadOnNewLink(window: LinkWindow): void {
  window.addEventListener('hashchange', () => {
    if (window.location.hash !== '') window.location.reload()
  })
}

/**
 * A mail or a QR code keeps its token in the fragment, which no request carries. The page drops the fragment before it calls the API, so the
 * token is not left in the address bar, the history or a bookmark.
 */
export function takeLink({ location, history }: Address): Link {
  const { hash, pathname, search } = location
  if (hash === '') return { token: null, username: null }
  history.replaceState(history.state, '', pathname + search)
  const fragment = new URLSearchParams(hash.slice(1))
  const login = fragment.get('login') ?? ''
  return { token: fragment.get('token') || null, username: USERNAME.test(login) ? login : null }
}
