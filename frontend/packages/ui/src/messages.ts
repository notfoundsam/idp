import type { UiTranslate } from './i18n'

/** The answers that read the same in the login and the console. */
export type SharedProblem = 'rejected' | 'outdated' | 'unreachable' | 'unexpected'

export function sharedMessage(t: UiTranslate, problem: SharedProblem): string {
  switch (problem) {
    case 'rejected':
      return t('problem.rejected')
    case 'outdated':
      return t('problem.outdated')
    case 'unreachable':
      return t('problem.unreachable')
    case 'unexpected':
      return t('problem.unexpected')
  }
}

export function throttled(t: UiTranslate, retryAfter: number | null): string {
  return retryAfter === null ? t('problem.throttledWithoutWait') : t('problem.throttled', { count: retryAfter })
}
