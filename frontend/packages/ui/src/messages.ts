import type { UiTranslate } from './i18n'

/** The answers that read the same in the login and the console. */
export type SharedProblem = 'rejected' | 'outdated' | 'unreachable' | 'unexpected'

export function sharedMessage(t: UiTranslate, problem: SharedProblem): string {
  return t(`problem.${problem}` as const)
}

/** The minutes of a wait too long to be told in seconds, or null for one that is not. */
export const longWait = (seconds: number) => (seconds > 120 ? Math.ceil(seconds / 60) : null)

export function throttled(t: UiTranslate, retryAfter: number | null): string {
  if (retryAfter === null) return t('problem.throttledWithoutWait')
  const minutes = longWait(retryAfter)
  return minutes === null ? t('problem.throttled', { count: retryAfter }) : t('problem.throttledLong', { count: minutes })
}
