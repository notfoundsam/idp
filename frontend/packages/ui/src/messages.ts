import type { UiTranslate } from './i18n'

/** The answers that read the same in the login and the console. */
export type SharedProblem = 'rejected' | 'outdated' | 'unreachable' | 'unexpected'

export function sharedMessage(t: UiTranslate, problem: SharedProblem): string {
  return t(`problem.${problem}` as const)
}

export function throttled(t: UiTranslate, retryAfter: number | null): string {
  return retryAfter === null ? t('problem.throttledWithoutWait') : t('problem.throttled', { count: retryAfter })
}
