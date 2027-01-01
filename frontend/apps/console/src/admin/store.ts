import { defineStore } from 'pinia'
import type { ConsoleTranslate } from '../i18n'
import type { Explanation } from './entitlements'

type PlainNotice =
  | 'notice.resent'
  | 'notice.roleChanged'
  | 'notice.blocked'
  | 'notice.unblocked'
  | 'notice.userSessionsEnded'
  | 'notice.mfaReset'
  | 'notice.usernameSaved'
  | 'notice.usernameSavedLinkOut'
  | 'notice.usernameRemoved'
  | 'notice.emailRemoved'
  | 'notice.emailRemovedBlocked'
  | 'notice.directoryDisconnected'
  | 'notice.rotationStarted'
  | 'notice.rotationCompleted'

type NamedNotice = 'notice.tokenRevoked' | 'notice.groupCreated' | 'notice.groupDeleted' | 'notice.invited' | 'notice.added' | 'notice.erased' | 'notice.connected' | 'notice.removed'

type CountedNotice = 'notice.joined' | 'notice.left' | 'notice.assigned' | 'notice.revoked'

/** What a change tells the admin, kept as a key with its values, so that it shows in the language of the page. */
export type AdminNotice =
  | { readonly key: PlainNotice }
  | { readonly key: NamedNotice; readonly name: string }
  | { readonly key: CountedNotice; readonly count: number }

export function noticeText(t: ConsoleTranslate, notice: AdminNotice): string {
  if ('name' in notice) return t(notice.key, { name: notice.name })
  if ('count' in notice) return t(notice.key, { count: notice.count })
  return t(notice.key)
}

/**
 * What an admin is told on the page a change leads to, such as the users after an erasure; the page takes it once. And the
 * explanation of a change the plan refused, which the admin pages show until it is closed.
 */
export const useAdminStore = defineStore('admin', {
  state: () => ({
    notice: null as AdminNotice | null,
    refusal: null as Explanation | null,
    /** A new user without an email, whose card makes the QR code at once. The next card takes it, whoever it is about. */
    handOver: null as string | null,
  }),
  actions: {
    take(): AdminNotice | null {
      const notice = this.notice
      this.notice = null
      return notice
    },
    takeHandOver(): string | null {
      const user = this.handOver
      this.handOver = null
      return user
    },
  },
})
