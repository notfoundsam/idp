import type { AccessLink } from '@idp/api-client'
import { computed, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, type RouteLocationNormalized } from 'vue-router'

/** An activation link sets the first password, a reset link a new one. */
export type LinkKind = 'activation' | 'reset'

/** The token and the username travel in the fragment, which reaches no server. */
export function addressOf(host: string, kind: LinkKind, link: AccessLink): string {
  const page = kind === 'activation' ? 'invite' : 'reset-password'
  return `https://${host}/${page}#${new URLSearchParams({ token: link.token, login: link.username }).toString()}`
}

export const holderOf = ({ name, username }: AccessLink) => (name === null ? username : `${name} (${username})`)

const HOLD_MS = 10_000

/**
 * Keeps the admin on a page that shows links nobody can read again. From the request on, since the server ends the links before when it
 * answers, and nobody would see the new ones. Only for a while, so an answer that never comes does not lock the page. The logout is
 * never stopped. [stopped] hears of each navigation that was, and `held` tells it until the next request.
 */
export function useLinkHold(shown: () => boolean, stopped: (to: RouteLocationNormalized) => void = () => undefined) {
  /** When the request that has no answer yet was sent. */
  const askedAt = ref<number | null>(null)
  const held = ref(false)
  let signingOut = false
  const holds = () => !signingOut && (shown() || (askedAt.value !== null && Date.now() - askedAt.value < HOLD_MS))

  function stay(to: RouteLocationNormalized) {
    // The session is over by then. After a new release the page of the logout loads with a full navigation, which must not ask either.
    if (to.name === 'signed-out') signingOut = true
    if (!holds()) return true
    held.value = true
    stopped(to)
    return false
  }
  onBeforeRouteLeave(stay)
  onBeforeRouteUpdate(stay)

  const ask = (event: BeforeUnloadEvent) => {
    if (holds()) event.preventDefault()
  }
  watch(() => askedAt.value !== null || shown(), (now, _, onCleanup) => {
    if (!now) return
    window.addEventListener('beforeunload', ask)
    onCleanup(() => window.removeEventListener('beforeunload', ask))
  })

  /** [request] also keeps its answer, so that no moment passes between the end of the request and the links on the page. */
  async function requesting(request: () => Promise<void>) {
    held.value = false
    askedAt.value = Date.now()
    try {
      await request()
    } finally {
      askedAt.value = null
    }
  }

  return { held, pending: computed(() => askedAt.value !== null), requesting }
}
