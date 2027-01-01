import { ApiError, NEW_DEVICE_LIMITED, UPGRADE_REQUIRED } from '@idp/api-client'
import { longWait, sharedMessage, throttled, type UiTranslate } from '@idp/ui'
import type { LoginTranslate } from './i18n'
import type { Problem } from './login'

export interface Trouble {
  problem: Problem
  retryAfter: number | null
}

/** What a failed call means to the user, for the answers that read the same on every page. */
export function troubleOf(error: unknown): Trouble {
  if (!(error instanceof ApiError)) return { problem: error instanceof DOMException ? 'rejected' : 'unreachable', retryAfter: null }
  switch (error.status) {
    case 422:
      return { problem: 'rejected', retryAfter: null }
    case 429:
      return { problem: error.error === NEW_DEVICE_LIMITED ? 'new-device-limited' : 'throttled', retryAfter: error.retryAfter }
    case UPGRADE_REQUIRED:
      return { problem: 'outdated', retryAfter: null }
    default:
      return { problem: 'unexpected', retryAfter: null }
  }
}

export function messageOf(t: LoginTranslate, ui: UiTranslate, problem: Problem, retryAfter: number | null): string {
  switch (problem) {
    case 'throttled':
      return throttled(ui, retryAfter)
    case 'new-device-limited':
      return newDeviceLimited(t, retryAfter)
    case 'rejected':
    case 'outdated':
    case 'unreachable':
    case 'unexpected':
      return sharedMessage(ui, problem)
    case 'broken-link':
      return t('problem.brokenLink')
  }
}

function newDeviceLimited(t: LoginTranslate, retryAfter: number | null): string {
  if (retryAfter === null) return t('problem.newDeviceLimitedWithoutWait')
  const minutes = longWait(retryAfter)
  return minutes === null ? t('problem.newDeviceLimited', { count: retryAfter }) : t('problem.newDeviceLimitedLong', { count: minutes })
}
