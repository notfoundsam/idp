import { ApiError, UPGRADE_REQUIRED } from '@idp/api-client'
import { translator, UI_TEXTS, uiEn } from '@idp/ui'
import { describe, expect, test } from 'vitest'
import { LOGIN_TEXTS, loginEn } from './i18n'
import type { Problem } from './login'
import { messageOf, troubleOf } from './problems'
import { testI18n } from './testing'

function translators(languages: readonly string[]) {
  const i18n = testI18n(languages)
  return { t: translator(i18n, LOGIN_TEXTS).t, ui: translator(i18n, UI_TEXTS).t }
}

describe('the text of a problem', () => {
  /** A new problem fails the types here until it has its text. */
  const ENGLISH: { readonly [P in Problem]: string } = {
    rejected: uiEn['problem.rejected'],
    throttled: 'Too many attempts. Try again in 30 seconds.',
    'new-device-limited': 'Too many login attempts from new devices. Try again in 30 seconds, or use a device you have logged in from before.',
    outdated: uiEn['problem.outdated'],
    unreachable: uiEn['problem.unreachable'],
    'broken-link': loginEn['problem.brokenLink'],
    unexpected: uiEn['problem.unexpected'],
  }

  test.each(Object.entries(ENGLISH))('%s reads in English', (problem, text) => {
    const { t, ui } = translators(['en-US'])
    expect(messageOf(t, ui, problem as Problem, 30)).toBe(text)
  })

  test('a limit without a wait still says to wait', () => {
    const { t, ui } = translators(['en-US'])
    expect(messageOf(t, ui, 'throttled', null)).toBe(uiEn['problem.throttledWithoutWait'])
    expect(messageOf(t, ui, 'throttled', 1)).toBe('Too many attempts. Try again in 1 second.')
  })

  test('every problem reads in Russian, with the plural form of the wait', () => {
    const { t, ui } = translators(['ru-RU'])
    expect(messageOf(t, ui, 'broken-link', null)).toBe(LOGIN_TEXTS.ru['problem.brokenLink'])
    expect(messageOf(t, ui, 'unreachable', null)).toBe(UI_TEXTS.ru['problem.unreachable'])
    expect(messageOf(t, ui, 'throttled', 5)).toBe('Слишком много попыток. Попробуйте снова через 5 секунд.')
    for (const problem of Object.keys(ENGLISH) as Problem[]) expect(messageOf(t, ui, problem, 2)).not.toBe(ENGLISH[problem])
  })

  test('a limit on new devices sends to a known device, with the wait when the server tells it', () => {
    const { t, ui } = translators(['en-US'])
    expect(messageOf(t, ui, 'new-device-limited', null)).toBe(
      'Too many login attempts from new devices. Try again later, or use a device you have logged in from before.',
    )
    expect(messageOf(t, ui, 'new-device-limited', 1)).toBe(
      'Too many login attempts from new devices. Try again in 1 second, or use a device you have logged in from before.',
    )
  })

  test('a limit on new devices reads in Russian, with the plural form of the wait', () => {
    const { t, ui } = translators(['ru-RU'])
    expect(messageOf(t, ui, 'new-device-limited', null)).toBe(
      'Слишком много попыток входа с новых устройств. Попробуйте позже или войдите с устройства, с которого уже входили.',
    )
    expect(messageOf(t, ui, 'new-device-limited', 21)).toBe(
      'Слишком много попыток входа с новых устройств. Попробуйте снова через 21 секунду или войдите с устройства, с которого уже входили.',
    )
    expect(messageOf(t, ui, 'new-device-limited', 3)).toContain('через 3 секунды')
    expect(messageOf(t, ui, 'new-device-limited', 11)).toContain('через 11 секунд ')
  })

  test.each([
    ['en-US', '120 seconds,', '3 minutes,', '6 minutes,'],
    ['ru-RU', 'через 120 секунд ', 'через 3 минуты ', 'через 6 минут '],
    ['ja-JP', '120秒後', '3分後', '6分後'],
  ])('a long wait of the limit on new devices is told in minutes in %s, as the other limits are', (language, seconds, soon, later) => {
    const { t, ui } = translators([language])
    expect(messageOf(t, ui, 'new-device-limited', 120)).toContain(seconds)
    expect(messageOf(t, ui, 'new-device-limited', 121)).toContain(soon)
    expect(messageOf(t, ui, 'new-device-limited', 360)).toContain(later)
    expect(messageOf(t, ui, 'new-device-limited', 360)).not.toContain('{count}')
  })

  test('a limit on new devices reads in Japanese', () => {
    const { t, ui } = translators(['ja-JP'])
    expect(messageOf(t, ui, 'new-device-limited', null)).toBe(LOGIN_TEXTS.ja['problem.newDeviceLimitedWithoutWait'])
    expect(messageOf(t, ui, 'new-device-limited', 30)).toBe(
      '新しいデバイスからのサインイン試行が多すぎます。30秒後にもう一度お試しいただくか、以前サインインしたことのあるデバイスをお使いください。',
    )
  })

  test('every problem reads in Japanese', () => {
    const { t, ui } = translators(['ja-JP'])
    expect(messageOf(t, ui, 'broken-link', null)).toBe(LOGIN_TEXTS.ja['problem.brokenLink'])
    expect(messageOf(t, ui, 'rejected', null)).toBe(UI_TEXTS.ja['problem.rejected'])
  })
})

describe('what a failed call means', () => {
  test('the answers of the API', () => {
    expect(troubleOf(new ApiError(422, null))).toEqual({ problem: 'rejected', retryAfter: null })
    expect(troubleOf(new ApiError(429, 12))).toEqual({ problem: 'throttled', retryAfter: 12 })
    expect(troubleOf(new ApiError(UPGRADE_REQUIRED, null))).toEqual({ problem: 'outdated', retryAfter: null })
    expect(troubleOf(new ApiError(500, null))).toEqual({ problem: 'unexpected', retryAfter: null })
  })

  test('only the budget of new devices is told apart from the other limits', () => {
    expect(troubleOf(new ApiError(429, 12, 'new_device_limited'))).toEqual({ problem: 'new-device-limited', retryAfter: 12 })
    expect(troubleOf(new ApiError(429, null, 'new_device_limited'))).toEqual({ problem: 'new-device-limited', retryAfter: null })
    expect(troubleOf(new ApiError(429, 12, 'something_else'))).toEqual({ problem: 'throttled', retryAfter: 12 })
    expect(troubleOf(new ApiError(422, null, 'new_device_limited'))).toEqual({ problem: 'rejected', retryAfter: null })
  })

  test('a passkey the browser refused is told apart from a server out of reach', () => {
    expect(troubleOf(new DOMException('aborted', 'NotAllowedError'))).toEqual({ problem: 'rejected', retryAfter: null })
    expect(troubleOf(new TypeError('Failed to fetch'))).toEqual({ problem: 'unreachable', retryAfter: null })
  })
})
