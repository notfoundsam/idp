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

  test('a passkey the browser refused is told apart from a server out of reach', () => {
    expect(troubleOf(new DOMException('aborted', 'NotAllowedError'))).toEqual({ problem: 'rejected', retryAfter: null })
    expect(troubleOf(new TypeError('Failed to fetch'))).toEqual({ problem: 'unreachable', retryAfter: null })
  })
})
