import { ApiError, Release, type AccountClient, type AdminClient, type Entitlements, type Factors, type Overview, type Sessions } from '@idp/api-client'
import { createI18n, translator, type Locale, type MatchMedia, type MediaQuery } from '@idp/ui'
import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { vi } from 'vitest'
import { reactive, type Component } from 'vue'
import { createMemoryHistory } from 'vue-router'
import { ENTITLEMENTS } from './admin/entitlements'
import App from './App.vue'
import { createConsole } from './console'
import { CONSOLE_TEXTS } from './i18n'

/** The texts of the console in [locale], as a page in that language shows them. */
export function textsIn(locale: Locale) {
  return translator(createI18n({ languages: [locale], storage: () => ({ getItem: () => null, setItem: () => undefined }) }), CONSOLE_TEXTS).t
}

export const en = textsIn('en')

/** A link that would run a script, joined so that lint lets the tests name it. */
export const SCRIPT_URL = ['java', 'script:alert(1)'].join('')

export const refused = (status: number, error: string | null = null) => new ApiError(status, null, error)

/** The link that a change needing a fresh login shows, which leads back to [page] of the console. */
export const freshLoginTo = (page: string) => `/login/?reauthenticate&return=${encodeURIComponent(`/console${page}`)}`

export const EMAIL = 'alice@acme.test'

export const factorsWith = (overrides: Partial<Factors> = {}): Factors => ({
  totp: false,
  passkeys: [],
  recoveryCodesLeft: 0,
  ...overrides,
})

export const sessionsOf = (...others: string[]): Sessions => ({
  email: EMAIL,
  username: null,
  role: 'USER',
  sessions: [
    { id: 'current', current: true, authenticatedAt: '2026-11-03T08:00:00Z', lastSeenAt: '2026-11-03T09:00:00Z', ip: '192.0.2.1', userAgent: 'This one' },
    ...others.map((id) => ({
      id,
      current: false,
      authenticatedAt: '2026-11-02T08:00:00Z',
      lastSeenAt: '2026-11-02T09:00:00Z',
      ip: null,
      userAgent: `Browser ${id}`,
    })),
  ],
})

export const adminSessions = (): Sessions => ({ ...sessionsOf(), role: 'TENANT_ADMIN' })

type Answer = unknown

/** The two clients name no operation alike, so one script answers both. */
export type Operation = keyof AccountClient | keyof AdminClient

/** A client that answers each operation from a queue the test fills, repeating the last answer, and records what it was asked. */
export function scriptedClient() {
  const answers = new Map<string, Answer[]>()
  const fallbacks = new Map<string, Answer>()
  const calls: { operation: string; args: unknown[] }[] = []

  /** Answers [operation] where a test names no answer, for what a page reads and the test is not about. */
  function fallback(operation: Operation, value: Answer) {
    fallbacks.set(operation, value)
  }

  function answer(operation: Operation, ...values: Answer[]) {
    answers.set(operation, [...(answers.get(operation) ?? []), ...values])
  }

  const client = new Proxy({} as AccountClient & AdminClient, {
    get: (_, operation: string) =>
      async (...args: unknown[]) => {
        calls.push({ operation, args })
        const queue = answers.get(operation) ?? (fallbacks.has(operation) ? [fallbacks.get(operation)] : [])
        if (queue.length === 0) throw new Error(`No answer for ${operation}`)
        const next = queue.length > 1 ? queue.shift() : queue[0]
        if (next instanceof Error) throw next
        return next
      },
  })
  const called = (operation: Operation) => calls.filter((it) => it.operation === operation)
  return { client, answer, fallback, calls, called }
}

/** Local storage of a test, empty for each console, so a language picked in one test does not reach the next. */
const storageOf = (stored: Map<string, string>) => ({
  getItem: (key: string) => stored.get(key) ?? null,
  setItem: (key: string, value: string) => void stored.set(key, value),
})

/** A viewport whose width a test sets and changes; it answers the `min-width` queries of the pages. */
export function viewport(width: number) {
  const queries = new Set<{ min: number; listeners: Set<(event: MediaQueryListEvent) => void> }>()
  const matchMedia: MatchMedia = (query) => {
    const min = Number(/\(min-width: (\d+)px\)/.exec(query)?.[1] ?? '0')
    const listeners = new Set<(event: MediaQueryListEvent) => void>()
    queries.add({ min, listeners })
    return {
      get matches() {
        return width >= min
      },
      addEventListener: (_: string, listener: (event: MediaQueryListEvent) => void) => listeners.add(listener),
      removeEventListener: (_: string, listener: (event: MediaQueryListEvent) => void) => listeners.delete(listener),
    } as MediaQuery
  }
  function resize(to: number) {
    const before = width
    width = to
    for (const { min, listeners } of queries) {
      if (before >= min === to >= min) continue
      for (const listener of listeners) listener({ matches: to >= min } as MediaQueryListEvent)
    }
  }
  return { matchMedia, resize }
}

/** A phone, below the breakpoint from which the navigation stays beside the page. */
export const PHONE = 390

export async function consoleAt(
  path: string,
  options: { credentials?: CredentialsContainer | null; version?: string; languages?: readonly string[]; width?: number } = {},
) {
  const scripted = scriptedClient()
  const screen = viewport(options.width ?? 1280)
  const release = reactive(new Release(options.version ?? '1.0.0'))
  const stored = new Map<string, string>()
  const browser = {
    host: 'acme.idp.test',
    languages: options.languages ?? ['en-US'],
    stored,
    storage: () => storageOf(stored),
    credentials: options.credentials ?? null,
    matchMedia: screen.matchMedia,
    assigned: [] as string[],
    reloads: 0,
    prints: 0,
    assign(url: string) {
      browser.assigned.push(url)
    },
    reload() {
      browser.reloads++
    },
    /** As a browser, which tells a page that it prints also when the user cancels. */
    print() {
      browser.prints++
      window.dispatchEvent(new Event('beforeprint'))
      window.dispatchEvent(new Event('afterprint'))
    },
  }
  const history = createMemoryHistory('/console/')
  const built = createConsole({ client: scripted.client, admin: scripted.client, release, browser, history, strictTexts: true })
  return {
    ...scripted,
    ...built,
    release,
    browser,
    resize: screen.resize,
    async start() {
      await built.router.push(path)
      const wrapper = mount(App, { global: { plugins: [built.plugin] }, attachTo: document.body })
      await settle()
      return wrapper
    },
  }
}

export const HUB: Entitlements = {
  plan: 'HUB',
  features: ['CONSOLE_USERS', 'CUSTOM_POLICY', 'CUSTOM_APPS', 'GROUPS', 'OUTBOUND_SCIM', 'DIRECTORY_IMPORT', 'CUSTOM_SUBDOMAIN'],
  limits: { MAX_USERS: null },
  usage: { MAX_USERS: 12 },
  salesContact: null,
}

export const FREE: Entitlements = { plan: 'FREE', features: [], limits: { MAX_USERS: 100 }, usage: { MAX_USERS: 12 }, salesContact: null }

/** An organisation at work that needs nothing. */
export const overviewWith = (overrides: Partial<Overview> = {}): Overview => ({
  users: { INVITED: 0, ACTIVE: 12, BLOCKED: 1 },
  awaitingLink: 0,
  activeAdmins: 2,
  groups: 3,
  serviceProviders: 4,
  accessGiven: true,
  expiringTokens: [],
  failingServices: [],
  rotationStarted: false,
  events: [],
  names: {},
  ...overrides,
})

/** The console of an admin, whose layout reads the sessions and the first page the factors, and whose admin pages the entitlements. */
export async function adminAt(path: string, ...entitlements: Entitlements[]) {
  const page = await consoleAt(path)
  page.answer('getSessions', adminSessions())
  page.answer('getFactors', factorsWith())
  page.answer('getEntitlements', ...(entitlements.length > 0 ? entitlements : [HUB]))
  page.fallback('listUsers', { users: [], total: 0 })
  page.fallback('countAwaitingLink', 0)
  page.fallback('getOverview', overviewWith())
  if (path.split('?')[0] === '/admin/users') {
    page.fallback('listGroups', [])
    page.fallback('listServiceProviders', [])
  }
  return page
}

/** A component of the admin pages alone, over [entitlements] as if a page had read them; over none, their read fails. */
export async function alone(component: Component, entitlements: Entitlements | null, options: { props?: object; slots?: object } = {}) {
  const page = await consoleAt('/')
  if (entitlements === null) page.answer('getEntitlements', refused(503))
  else page.queries.setQueryData(ENTITLEMENTS, entitlements)
  const wrapper = mount(component, { ...options, global: { plugins: [page.plugin] }, attachTo: document.body })
  await settle()
  return { ...page, wrapper }
}

export async function submit(wrapper: VueWrapper, form: string) {
  await wrapper.get(`[data-testid="${form}"]`).trigger('submit')
  await settle()
}

export function button(wrapper: VueWrapper, name: string): DOMWrapper<HTMLButtonElement> {
  const found = wrapper.findAll('button').find((it) => it.text() === name)
  if (found === undefined) throw new Error(`No button "${name}" in ${wrapper.text()}`)
  return found as DOMWrapper<HTMLButtonElement>
}

export const hasButton = (wrapper: VueWrapper, name: string) => wrapper.findAll('button').some((it) => it.text() === name)

export async function click(wrapper: VueWrapper, name: string) {
  await button(wrapper, name).trigger('click')
  await settle()
}

const press = (target: Element | null | undefined, key: string) =>
  target?.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }))

/** The menus and dialogs render outside the app, at the end of the body. */
export const inBody = <E extends Element = HTMLElement>(selector: string) => [...document.body.querySelectorAll<E>(selector)]

export const bodyButton = (name: string) => inBody<HTMLButtonElement>('button').find((it) => it.textContent?.trim() === name)

/** An element of an open dialog, which renders at the end of the body, to fill in or submit as in the app. */
export function bodyGet<E extends Element = HTMLElement>(selector: string): DOMWrapper<E> {
  const found = document.body.querySelector<E>(selector)
  if (found === null) throw new Error(`No ${selector} in ${document.body.textContent}`)
  return new DOMWrapper(found)
}

export async function clickInBody(name: string) {
  const found = bodyButton(name)
  if (found === undefined) throw new Error(`No button "${name}" in ${document.body.textContent}`)
  found.click()
  await settle()
}

/** Opens the menu that [label] names from the keyboard and picks the item [item], as a user would. */
export async function chooseFrom(label: string, item: string) {
  const trigger = inBody<HTMLButtonElement>(`button[aria-label="${label}"]`)[0]
  if (trigger === undefined) throw new Error(`No menu "${label}" in ${document.body.textContent}`)
  trigger.focus()
  press(trigger, 'Enter')
  await flushPromises()
  const found = inBody('[role="menuitem"], [role="menuitemradio"]').find((it) => it.textContent?.trim() === item)
  if (found === undefined) throw new Error(`No item "${item}" in the menu "${label}"`)
  found.focus()
  press(found, 'Enter')
  await settle()
}

export const signOut = () => chooseFrom('Account menu', 'Sign out')

/** Lazy pages and queries resolve over several ticks. */
export async function settle() {
  for (let i = 0; i < 5; i++) {
    await vi.dynamicImportSettled()
    await flushPromises()
    await new Promise((resolve) => setTimeout(resolve, 0))
  }
}
