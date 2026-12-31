import type { UiTranslate } from './i18n'

/** The answers that read the same in the login and the console. */
export type SharedProblem = 'rejected' | 'outdated' | 'unreachable' | 'unexpected'

export function sharedMessage(t: UiTranslate, problem: SharedProblem): string {
  return t(`problem.${problem}` as const)
}

/** Beyond this many seconds a wait is told in minutes. */
const LONG_WAIT = 120

export function throttled(t: UiTranslate, retryAfter: number | null): string {
  if (retryAfter === null) return t('problem.throttledWithoutWait')
  return retryAfter > LONG_WAIT ? t('problem.throttledLong', { count: Math.ceil(retryAfter / 60) }) : t('problem.throttled', { count: retryAfter })
}
