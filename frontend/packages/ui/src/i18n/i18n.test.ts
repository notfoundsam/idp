import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { defineComponent, h, nextTick } from 'vue'
import { cookieStorage, createI18n, detectLocale, LOCALE_KEY, setLocale, translator, UI_TEXTS, useI18n, type Dictionaries, type LocaleWindow } from '.'
import { sharedMessage, throttled } from '../messages'

function storage(initial: string | null = null) {
  const writes: [string, string][] = []
  return {
    writes,
    getItem: (key: string) => (key === LOCALE_KEY ? initial : null),
    setItem: (key: string, value: string) => void writes.push([key, value]),
  }
}

const windowWith = (languages: readonly string[], stored = storage()): LocaleWindow & { stored: typeof stored } => ({
  languages,
  stored,
  storage: () => stored,
})

const blocked = (languages: readonly string[]): LocaleWindow => ({
  languages,
  storage: () => {
    throw new DOMException('The operation is insecure.', 'SecurityError')
  },
})

const failing = (languages: readonly string[], value: string | null): LocaleWindow => ({
  languages,
  storage: () => ({
    getItem: () => value,
    setItem: () => {
      throw new DOMException('The quota has been exceeded.', 'QuotaExceededError')
    },
  }),
})

const english = { greeting: 'Hello, {name}', plain: 'Plain', files: { one: '{count} file in {folder}', other: '{count} files in {folder}' } } as const

const TEXTS: Dictionaries<typeof english> = {
  en: english,
  ru: {
    greeting: 'Привет, {name}',
    plain: 'Просто',
    files: { one: '{count} файл в {folder}', few: '{count} файла в {folder}', many: '{count} файлов в {folder}', other: '{count} файла в {folder}' },
  },
  ja: { greeting: 'こんにちは、{name}', plain: 'シンプル', files: { other: '{folder} に {count} 個のファイル' } },
}

const textsIn = (locale: 'en' | 'ru' | 'ja', options: { strict?: boolean } = { strict: true }) => {
  const i18n = createI18n(windowWith([locale]), options)
  return { i18n, ...translator(i18n, TEXTS) }
}

afterEach(() => {
  document.documentElement.lang = 'en'
})

describe('the language of the page', () => {
  test('is the one the user picked', () => {
    expect(detectLocale(windowWith(['ja-JP'], storage('ru')))).toBe('ru')
  })

  test('without a pick is the first language of the browser the pages speak, by its primary tag', () => {
    expect(detectLocale(windowWith(['de-DE', 'ru-RU', 'ja']))).toBe('ru')
    expect(detectLocale(windowWith(['JA-jp', 'en']))).toBe('ja')
    expect(detectLocale(windowWith(['en-GB', 'ru']))).toBe('en')
  })

  test('falls back to English when the browser names none of them', () => {
    expect(detectLocale(windowWith(['de-DE', 'fr']))).toBe('en')
    expect(detectLocale(windowWith([]))).toBe('en')
  })

  test('ignores a stored value that names no language of the pages', () => {
    for (const value of ['de', 'EN', '', '__proto__', 'ru-RU']) {
      expect(detectLocale(windowWith(['ja'], storage(value)))).toBe('ja')
    }
  })

  test('falls back silently where the browser blocks storage', () => {
    expect(detectLocale(blocked(['ru-RU']))).toBe('ru')
    expect(detectLocale(blocked([]))).toBe('en')
  })

  test('is detected from the browser without a write', () => {
    for (const stored of [null, 'de']) {
      const window = windowWith(['ru-RU'], storage(stored))
      expect(createI18n(window).locale.value).toBe('ru')
      expect(window.stored.writes).toEqual([])
    }
  })

  test('is written again on every start once it was picked, so its cookie lives on', () => {
    const window = windowWith(['ru-RU'], storage('ja'))
    expect(createI18n(window).locale.value).toBe('ja')
    expect(window.stored.writes).toEqual([[LOCALE_KEY, 'ja']])
    expect(createI18n(failing(['ru'], 'ja')).locale.value).toBe('ja')
  })

  test('names the language of <html> when the plugin is installed', () => {
    const wrapper = mount(defineComponent({ render: () => null }), { global: { plugins: [createI18n(windowWith(['ja']))] } })
    expect(document.documentElement.lang).toBe('ja')
    wrapper.unmount()
  })
})

describe('the cookie of the language', () => {
  test('is found by its whole name among the others', () => {
    const among = (cookie: string) => cookieStorage({ cookie }).getItem(LOCALE_KEY)
    expect(among('__Host-csrf=abc; __Host-locale=ru')).toBe('ru')
    expect(among('__Host-locale=ja; __Host-csrf=abc')).toBe('ja')
    expect(among('x__Host-locale=ru; __Host-locale2=ja')).toBeNull()
    expect(among('')).toBeNull()
  })

  test('is bound to the host, sent over TLS alone and kept for a year', () => {
    const document = { cookie: '' }
    cookieStorage(document).setItem(LOCALE_KEY, 'ru')
    expect(document.cookie).toBe('__Host-locale=ru; Path=/; Secure; SameSite=Lax; Max-Age=31536000')
  })
})

describe('a pick of a language', () => {
  test('is stored, names the language of <html> and shows the texts in it', async () => {
    const window = windowWith(['en-US'])
    const i18n = createI18n(window, { strict: true })
    const Greeting = defineComponent({
      setup() {
        const { t } = useI18n(TEXTS)
        return () => h('p', t('greeting', { name: 'Alice' }))
      },
    })
    const wrapper = mount(Greeting, { global: { plugins: [i18n] } })
    expect(wrapper.text()).toBe('Hello, Alice')

    setLocale(i18n, 'ru')
    await nextTick()
    expect(wrapper.text()).toBe('Привет, Alice')
    expect(window.stored.writes).toEqual([[LOCALE_KEY, 'ru']])
    expect(document.documentElement.lang).toBe('ru')
    expect(i18n.locale.value).toBe('ru')
  })

  test('lasts as long as the page where storage is blocked or full', () => {
    for (const window of [blocked(['en']), failing(['en'], null)]) {
      const i18n = createI18n(window)
      setLocale(i18n, 'ja')
      expect(i18n.locale.value).toBe('ja')
      expect(document.documentElement.lang).toBe('ja')
    }
  })
})

describe('a text', () => {
  test('fills in its placeholders, numbers in the format of the language', () => {
    expect(textsIn('en').t('greeting', { name: 'Alice' })).toBe('Hello, Alice')
    expect(textsIn('en').t('files', { count: 1200, folder: 'Docs' })).toBe('1,200 files in Docs')
    expect(textsIn('en').t('plain')).toBe('Plain')
  })

  test('takes the English form of a count', () => {
    const { t } = textsIn('en')
    expect(t('files', { count: 1, folder: 'a' })).toBe('1 file in a')
    expect(t('files', { count: 0, folder: 'a' })).toBe('0 files in a')
    expect(t('files', { count: 2, folder: 'a' })).toBe('2 files in a')
  })

  test('takes the Russian form of a count', () => {
    const { t } = textsIn('ru')
    expect([1, 2, 5, 11, 21, 22, 25].map((count) => t('files', { count, folder: 'a' }))).toEqual([
      '1 файл в a',
      '2 файла в a',
      '5 файлов в a',
      '11 файлов в a',
      '21 файл в a',
      '22 файла в a',
      '25 файлов в a',
    ])
    expect(t('files', { count: 1.5, folder: 'a' })).toBe('1,5 файла в a')
  })

  test('has one Japanese form for every count', () => {
    const { t } = textsIn('ja')
    expect([1, 2, 5].map((count) => t('files', { count, folder: 'a' }))).toEqual([
      'a に 1 個のファイル',
      'a に 2 個のファイル',
      'a に 5 個のファイル',
    ])
  })

  test('with an unknown key throws in tests and shows the key elsewhere', () => {
    const unknown = 'missing' as 'plain'
    expect(() => textsIn('en').t(unknown)).toThrow('No text for missing')
    expect(textsIn('en', {}).t(unknown)).toBe('missing')
  })

  test('takes no key from the prototype of the dictionary', () => {
    expect(() => textsIn('en').t('toString' as 'plain')).toThrow('No text for toString')
  })

  test('takes exactly the params its placeholders name, and a count when it is plural', () => {
    const { t } = textsIn('en')
    // @ts-expect-error the text has a placeholder
    expect(t('greeting')).toBe('Hello, {name}')
    // @ts-expect-error the placeholder is another one
    expect(t('greeting', { first: 'Alice' })).toBe('Hello, {name}')
    // @ts-expect-error the text has no placeholder
    expect(t('plain', { name: 'Alice' })).toBe('Plain')
    // @ts-expect-error a plural text needs the count
    expect(t('files', { folder: 'a' })).toBe('{count} files in a')
    // @ts-expect-error the count is a number
    expect(() => t('files', { count: '1', folder: 'a' })).not.toThrow()
    // @ts-expect-error no dictionary has the key
    expect(() => t('missing')).toThrow()
  })

  test('keeps a placeholder it has no value for', () => {
    const { t } = textsIn('en')
    expect(t('greeting', {} as { name: string })).toBe('Hello, {name}')
  })
})

describe('numbers and dates', () => {
  test('are in the format of the language', () => {
    expect(textsIn('en').n(1234.5)).toBe('1,234.5')
    expect(textsIn('ru').n(1234.5)).toMatch(/^1\s234,5$/)
    expect(textsIn('en').n(0.5, { style: 'percent' })).toBe('50%')
    const at = '2026-11-03T08:00:00Z'
    const utc = { dateStyle: 'long', timeZone: 'UTC' } as const
    expect(textsIn('en').d(at, utc)).toBe('November 3, 2026')
    expect(textsIn('ru').d(new Date(at), utc)).toMatch(/^3 ноября 2026\sг\.$/)
    expect(textsIn('ja').d(at, utc)).toBe('2026年11月3日')
    expect(textsIn('en').d(at)).toBe(new Intl.DateTimeFormat('en', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(at)))
  })

  test('follow a pick of another language in the default formats too', () => {
    const at = '2026-11-03T08:00:00Z'
    const defaultIn = (locale: string) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(at))
    const { i18n, n, d } = textsIn('en')
    expect([n(1234.5), d(at)]).toEqual(['1,234.5', defaultIn('en')])
    setLocale(i18n, 'ja')
    expect([n(1234.5), d(at)]).toEqual(['1,234.5', defaultIn('ja')])
    setLocale(i18n, 'ru')
    expect(n(1234.5)).toMatch(/^1\s234,5$/)
    expect(d(at)).toBe(defaultIn('ru'))
    setLocale(i18n, 'en')
    expect(d(at)).toBe(defaultIn('en'))
  })
})

describe('the shared answers', () => {
  test('name the wait of a throttled call when the server tells it, in the form of the count', () => {
    const en = translator(createI18n(windowWith(['en'])), UI_TEXTS).t
    const ru = translator(createI18n(windowWith(['ru'])), UI_TEXTS).t
    expect(throttled(en, 12)).toBe('Too many attempts. Try again in 12 seconds.')
    expect(throttled(en, 1)).toBe('Too many attempts. Try again in 1 second.')
    expect(throttled(en, 120)).toBe('Too many attempts. Try again in 120 seconds.')
    expect(throttled(en, 121)).toBe('Too many attempts. Try again in 3 minutes.')
    expect(throttled(ru, 3541)).toBe('Слишком много попыток. Попробуйте снова через 60 минут.')
    expect(throttled(en, null)).toBe('Too many attempts. Wait a moment and try again.')
    expect(throttled(ru, 21)).toBe('Слишком много попыток. Попробуйте снова через 21 секунду.')
    expect(throttled(ru, 3)).toBe('Слишком много попыток. Попробуйте снова через 3 секунды.')
    expect(throttled(ru, 11)).toBe('Слишком много попыток. Попробуйте снова через 11 секунд.')
  })

  test('read the same in both apps', () => {
    const { t } = translator(createI18n(windowWith(['en'])), UI_TEXTS)
    expect(sharedMessage(t, 'rejected')).toBe('That did not work. Check what you entered and try again.')
    expect(sharedMessage(t, 'outdated')).toBe('This page is out of date. Reload it to go on.')
    expect(sharedMessage(t, 'unreachable')).toBe('The server could not be reached. Check your connection and try again.')
    expect(sharedMessage(t, 'unexpected')).toBe('Something went wrong. Try again.')
  })
})
