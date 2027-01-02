import { inject, ref, type App, type InjectionKey, type Ref } from 'vue'
import { en } from './en'
import { ja } from './ja'
import { ru } from './ru'

export type Locale = 'en' | 'ru' | 'ja'

export const LOCALES: readonly Locale[] = ['en', 'ru', 'ja']

/** Each language is named in itself, so a user who cannot read the page still finds theirs. */
export const LANGUAGE_NAMES: { readonly [L in Locale]: string } = { en: 'English', ru: 'Русский', ja: '日本語' }

/** The cookie of the language, written only once the user picks one, see V14.3.3. The logout empties local storage and keeps it. */
export const LOCALE_KEY = '__Host-locale'

const YEAR_SECONDS = 31_536_000

/** The forms of a text that names a count; `Intl.PluralRules` picks one, `other` stands in for any form left out. */
export type Plural = { one?: string; few?: string; many?: string; other: string }

/**
 * The texts of the English dictionary, the one every other dictionary follows. Each is one literal: the type of a concatenation
 * is a mere string, whose placeholders the types of `t` could not see.
 */
export type Texts<T> = { readonly [K in keyof T]: string extends FormsOf<T[K]> ? 'one literal per text, not a concatenation' : string | Plural }

type FormsOf<V> = V extends string ? V : V[keyof V]

/** A dictionary of another language: the keys of the English one, each with any text, and any plural forms where it has them. */
export type Messages<T> = { readonly [K in keyof T]: T[K] extends string ? string : Plural }

export interface Dictionaries<T extends Texts<T>> {
  readonly en: T
  readonly ru: Messages<T>
  readonly ja: Messages<T>
}

type Placeholders<S> = S extends `${string}{${infer Name}}${infer Rest}` ? Name | Placeholders<Rest> : never

type Value = string | number

type TextParams<S> = { readonly [P in Placeholders<S>]: Value }

type PluralParams<V> = { readonly count: number } & { readonly [P in Exclude<Placeholders<V[keyof V]>, 'count'>]: Value }

type ParamsOf<V> = [V] extends [string] ? ([Placeholders<V>] extends [never] ? [] : [params: TextParams<V>]) : [params: PluralParams<V>]

/** Looks a text up by its key and fills in its `{name}` placeholders; a plural text takes the form of `count`. */
export type Translate<T> = <K extends keyof T & string>(key: K, ...params: ParamsOf<T[K]>) => string

/** What the i18n needs from the window, so a test can stand in for it. */
export interface LocaleWindow {
  readonly languages: readonly string[]
  storage(): LocaleStorage
}

type LocaleStorage = Pick<Storage, 'getItem' | 'setItem'>

/** `Lax`, as a browser may hide a `Strict` cookie from a page that a link of another site opened, such as the login of a service. */
export function cookieStorage(document: Pick<Document, 'cookie'>): LocaleStorage {
  return {
    getItem(key) {
      const cookie = document.cookie.split('; ').find((it) => it.startsWith(`${key}=`))
      return cookie === undefined ? null : cookie.slice(key.length + 1)
    },
    setItem(key, value) {
      document.cookie = `${key}=${value}; Path=/; Secure; SameSite=Lax; Max-Age=${YEAR_SECONDS}`
    },
  }
}

export interface I18n {
  install(app: App): void
  readonly locale: Ref<Locale>
  readonly window: LocaleWindow
  readonly strict: boolean
}

const I18N: InjectionKey<I18n> = Symbol('i18n')

export const isLocale = (value: unknown): value is Locale => LOCALES.some((it) => it === value)

function storedLocale(window: LocaleWindow): Locale | null {
  try {
    const stored = window.storage().getItem(LOCALE_KEY)
    return isLocale(stored) ? stored : null
  } catch {
    return null
  }
}

/** The language the user picked, else the first one of the browser this page speaks, else English. It never writes. */
export function detectLocale(window: LocaleWindow): Locale {
  const stored = storedLocale(window)
  if (stored !== null) return stored
  for (const tag of window.languages) {
    const language = tag.split('-')[0]?.toLowerCase()
    if (isLocale(language)) return language
  }
  return 'en'
}

function keep(window: LocaleWindow, locale: Locale) {
  try {
    window.storage().setItem(LOCALE_KEY, locale)
  } catch {
    // Without storage the choice lasts as long as the page.
  }
}

/**
 * Creates the plugin of the pages, in the language that [detectLocale] finds. A strict one throws on a key that no dictionary has,
 * as tests want; otherwise the page shows the key rather than break. A pick is written again on every start, since Safari ends a
 * cookie of a script after a week.
 */
export function createI18n(window: LocaleWindow, options: { strict?: boolean } = {}): I18n {
  const picked = storedLocale(window)
  if (picked !== null) keep(window, picked)
  const i18n: I18n = {
    locale: ref(detectLocale(window)),
    window,
    strict: options.strict ?? false,
    install(app: App) {
      app.provide(I18N, i18n)
      document.documentElement.lang = i18n.locale.value
    },
  }
  return i18n
}

/** The language the user picked: the pages keep it and show it from now on. Only the language switcher calls this. */
export function setLocale(i18n: I18n, locale: Locale) {
  keep(i18n.window, locale)
  document.documentElement.lang = locale
  i18n.locale.value = locale
}

export function injectI18n(): I18n {
  const i18n = inject(I18N)
  if (i18n === undefined) throw new Error('The i18n is not installed')
  return i18n
}

/** A formatter per language for the options the pages use most, as a list or a journal formats many values in one render. */
const pluralRules = new Map<Locale, Intl.PluralRules>()
const numberFormats = new Map<Locale, Intl.NumberFormat>()
const dateFormats = new Map<Locale, Intl.DateTimeFormat>()

function cached<T>(cache: Map<Locale, T>, locale: Locale, create: () => T): T {
  const found = cache.get(locale)
  if (found !== undefined) return found
  const created = create()
  cache.set(locale, created)
  return created
}

function formOf(forms: Plural, locale: Locale, count: number): string {
  switch (cached(pluralRules, locale, () => new Intl.PluralRules(locale)).select(count)) {
    case 'one':
      return forms.one ?? forms.other
    case 'few':
      return forms.few ?? forms.other
    case 'many':
      return forms.many ?? forms.other
    default:
      return forms.other
  }
}

const DATE_TIME: Intl.DateTimeFormatOptions = { dateStyle: 'medium', timeStyle: 'short' }

/** The texts of [dictionaries] and the formats of numbers and dates in the language of [i18n], which a render reads anew. */
export function translator<T extends Texts<T>>(i18n: I18n, dictionaries: Dictionaries<T>) {
  const n = (value: number, options?: Intl.NumberFormatOptions) =>
    options === undefined
      ? cached(numberFormats, i18n.locale.value, () => new Intl.NumberFormat(i18n.locale.value)).format(value)
      : new Intl.NumberFormat(i18n.locale.value, options).format(value)

  const d = (value: Date | string, options?: Intl.DateTimeFormatOptions) =>
    (options === undefined
      ? cached(dateFormats, i18n.locale.value, () => new Intl.DateTimeFormat(i18n.locale.value, DATE_TIME))
      : new Intl.DateTimeFormat(i18n.locale.value, options)
    ).format(typeof value === 'string' ? new Date(value) : value)

  const t: Translate<T> = (key, ...params) => {
    const locale = i18n.locale.value
    const dictionary = dictionaries[locale] as Messages<T>
    if (!Object.hasOwn(dictionary, key)) {
      if (i18n.strict) throw new Error(`No text for ${key}`)
      return key
    }
    const values = new Map<string, unknown>(Object.entries(params[0] ?? {}))
    const found: string | Plural = dictionary[key]
    const count = values.get('count')
    const text = typeof found === 'string' ? found : formOf(found, locale, typeof count === 'number' ? count : 0)
    return text.replace(/\{(\w+)\}/g, (placeholder, name: string) => {
      const value = values.get(name)
      if (typeof value === 'number') return n(value)
      return typeof value === 'string' ? value : placeholder
    })
  }

  return { t, n, d, locale: i18n.locale as Readonly<Ref<Locale>> }
}

/** The texts of [dictionaries] in the language of the page. */
export function useI18n<T extends Texts<T>>(dictionaries: Dictionaries<T>) {
  return translator(injectI18n(), dictionaries)
}

export type UiTexts = typeof en

export type UiTranslate = Translate<UiTexts>

export const UI_TEXTS: Dictionaries<UiTexts> = { en, ru, ja }

export { en as uiEn }
