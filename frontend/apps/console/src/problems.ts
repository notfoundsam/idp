import { ApiError, lacksFeature, needsReauthentication, reachedUserLimit, UPGRADE_REQUIRED } from '@idp/api-client'
import { sharedMessage, throttled, type UiTranslate } from '@idp/ui'
import type { ConsoleTranslate } from './i18n'

/** What a failed call means to the user. A refusal of the input reads differently on each form, so [rejected] names it there, and [conflict] what stands in the way. */
export function messageOf(t: ConsoleTranslate, ui: UiTranslate, error: unknown, rejected?: string, conflict?: string): string {
  if (needsReauthentication(error)) return t('problem.reauthenticate')
  if (lacksFeature(error)) return t('problem.planLacksFeature')
  if (reachedUserLimit(error)) return t('problem.usersFull')
  if (!(error instanceof ApiError)) return error instanceof DOMException ? t('problem.passkeyNotCreated') : sharedMessage(ui, 'unreachable')
  switch (error.status) {
    case 409:
      return conflict ?? sharedMessage(ui, 'unexpected')
    case 422:
      return rejected ?? sharedMessage(ui, 'rejected')
    case 429:
      return throttled(ui, error.retryAfter)
    case UPGRADE_REQUIRED:
      return sharedMessage(ui, 'outdated')
    default:
      return sharedMessage(ui, 'unexpected')
  }
}
