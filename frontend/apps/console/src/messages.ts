import { ApiError, lacksFeature, needsReauthentication, reachedUserLimit, UPGRADE_REQUIRED } from '@idp/api-client'
import { sharedMessage, throttled, type UiTranslate } from '@idp/ui'

/** The API refuses a wrong current password and a weak new one with the same empty answer, so the form names both. */
export const PASSWORD_REFUSED =
  'The current password is wrong, or the new one was refused. Check both against the rules above and try again.'

/** A wrong code and one that has to wait read the same. */
export const CODE_REFUSED = 'That code did not work. Wait for the next one in the app and try again.'

/** The policy keeps the last factor it asks for, so the replacement comes first. */
export const FACTOR_REQUIRED = 'Your organization requires this kind of sign-in. Add another one first, then remove this one.'

/** The plan changed since the page read it. The page reads it anew and hides what the plan no longer gives. */
export const PLAN_LACKS_FEATURE = 'Your plan does not include this. The page now shows what your plan includes.'

/** Blocked users do not count, so blocking or erasing one makes room. */
export const USERS_FULL =
  'Your organisation has as many invited and active users as its plan allows, so nobody can be invited or unblocked. Block or erase a user to make room.'

/** What a failed call means to the user. A refusal of the input reads differently on each form, so [rejected] names it there. */
export function messageOf(t: UiTranslate, error: unknown, rejected?: string): string {
  if (needsReauthentication(error)) return 'For this change, sign in again: your last sign-in is too old.'
  if (lacksFeature(error)) return PLAN_LACKS_FEATURE
  if (reachedUserLimit(error)) return USERS_FULL
  if (!(error instanceof ApiError)) return error instanceof DOMException ? 'The browser did not create a passkey. Try again.' : sharedMessage(t, 'unreachable')
  switch (error.status) {
    case 422:
      return rejected ?? sharedMessage(t, 'rejected')
    case 429:
      return throttled(t, error.retryAfter)
    case UPGRADE_REQUIRED:
      return sharedMessage(t, 'outdated')
    default:
      return sharedMessage(t, 'unexpected')
  }
}
