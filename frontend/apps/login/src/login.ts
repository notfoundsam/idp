import { ApiError, type AccountClient, type Client, type EnrolledFlow, type Flow, type Notice, type Release, type Step } from '@idp/api-client'
import { answerWithPasskey } from '@idp/ui'
import { reactive } from 'vue'
import { LOGIN_PATH, returnAddressOf } from './pages'
import type { PasskeyOffer } from './passkeyOffer'
import { troubleOf } from './problems'

export const DIRECT_LOGIN_TARGET = '/console/'

const KNOWN_STEPS: ReadonlySet<string> = new Set<Step>(['IDENTIFY', 'PASSWORD', 'SECOND_FACTOR', 'ENROLL_MFA', 'COMPLETE'])

export type Phase = 'loading' | 'invitation' | 'step' | 'recovery-codes' | 'notices' | 'passkey-offer' | 'leaving' | 'expired' | 'failed'

/** The phases with a form of their own, which stays on screen beside a problem. */
const KEPT_PHASES: ReadonlySet<Phase> = new Set<Phase>(['step', 'recovery-codes', 'invitation', 'passkey-offer'])

/** How long the login waits for the answer to a confirmation before it goes on without one. */
const CONFIRMATION_MS = 5_000

export type Problem = 'rejected' | 'throttled' | 'new-device-limited' | 'outdated' | 'unreachable' | 'broken-link' | 'unexpected'

export interface Navigation {
  search: string
  assign(url: string): void
  replace(url: string): void
}

export interface LoginDependencies {
  client: Client
  release: Release
  reload: () => boolean
  navigation: Navigation
  offer: PasskeyOffer
  account: Pick<AccountClient, 'confirmNotices'>
}

export interface LoginState {
  phase: Phase
  flow: Flow | null
  recoveryCodes: string[]
  notices: Notice[]
  /** A service waits for this login, and not for long. */
  serviceWaits: boolean
  problem: Problem | null
  retryAfter: number | null
  busy: boolean
  login: string | null
}

export function browserNavigation(window: Window): Navigation {
  return {
    search: window.location.search,
    assign: (url) => {
      const { href } = window.location
      const target = new URL(url, href)
      const samePage = target.hash !== '' && target.href.split('#')[0] === href.split('#')[0]
      if (!samePage) return window.location.assign(url)
      // The offer of a passkey has put the destination into the address, and going to an anchor of the same address loads nothing.
      window.history.replaceState(window.history.state, '', url)
      window.location.reload()
    },
    replace: (url) => window.history.replaceState(window.history.state, '', url),
  }
}

/**
 * Walks a flow the way the server leads it. A new release is loaded with a full reload when the page moves to another step, so a
 * form being filled in is never lost: the flow is in the URL and the reload goes on from where it stands.
 */
export function createLogin({ client, release, reload, navigation, offer, account }: LoginDependencies) {
  const state = reactive<LoginState>({
    phase: 'loading',
    flow: null,
    recoveryCodes: [],
    notices: [],
    serviceWaits: false,
    problem: null,
    retryAfter: null,
    busy: false,
    login: null,
  })
  let afterCodes: (() => Promise<void>) | null = null
  let passwordProved = false
  let passkeyUsed: 'none' | 'here' | 'elsewhere' = 'none'
  let destination = DIRECT_LOGIN_TARGET
  let offersPasskey = false
  let invitation: string | null = null
  let invitationFlow: string | null = null
  const returnTo = returnAddressOf(navigation.search)
  const returning = returnTo === null ? [] : [['return', returnTo]]
  /** The page to lead back to stays in the address, so a reload keeps it. */
  const flowUrl = (id: string) => `${LOGIN_PATH}?${new URLSearchParams([['flow', id], ...returning]).toString()}`
  const restartPath = returnTo === null ? LOGIN_PATH : `${LOGIN_PATH}?${new URLSearchParams(returning).toString()}`

  /** The console sends `?reauthenticate` when a change needs a fresh login, which proves every factor anew. */
  async function begin(): Promise<void> {
    const query = new URLSearchParams(navigation.search)
    const id = query.get('flow')
    await attempt(async () => {
      if (id !== null) return show(await client.getFlow(id))
      const started = query.has('reauthenticate') ? await client.startFlow({ reauthenticate: true }) : await client.startFlow()
      navigation.replace(flowUrl(started.id))
      return show(started)
    })
  }

  /** The token stays in memory only, so a reload before the password is set asks for the link again. */
  function beginInvitation(token: string | null): void {
    if (token === null) return fail('broken-link')
    invitation = token
    state.phase = 'invitation'
  }

  /**
   * A browser with a live session would be past the first step, so the flow ignores the session. Once the password is set, the
   * flow moves into the URL like any other, and the steps the policy asks for next survive a reload.
   */
  async function acceptInvitation(password: string): Promise<void> {
    const token = invitation
    if (token === null) return
    await attempt(async () => {
      const id = invitationFlow ?? (await client.startFlow({ reauthenticate: true })).id
      invitationFlow = id
      const next = await client.acceptInvitation(id, token, password)
      invitation = null
      navigation.replace(flowUrl(next.id))
      await show(next)
    })
  }

  async function show(next: Flow): Promise<void> {
    if (!KNOWN_STEPS.has(next.step)) {
      if (!reload()) fail('unexpected')
      return
    }
    const from = state.phase === 'step' ? state.flow?.step : undefined
    if (from === 'PASSWORD' && next.step !== 'PASSWORD') passwordProved = true
    if (next.step === 'COMPLETE') return complete(next.id, lacksPasskeyHere(from))
    const moved = state.phase !== 'step' || state.flow?.step !== next.step
    if (moved && release.newer && reload()) return
    state.flow = next
    state.phase = 'step'
    if (moved) clearProblem()
  }

  /**
   * A code, or a passkey of another device, means that this one may have none. Only a login whose first factor was proved on this
   * page counts, because a passkey is added only by a session whose full login is fresh.
   */
  function lacksPasskeyHere(from: Step | undefined): boolean {
    if (passkeyUsed === 'elsewhere') return from === 'IDENTIFY' || passwordProved
    return passkeyUsed === 'none' && from === 'SECOND_FACTOR' && passwordProved
  }

  /** The flow is spent by the time the page shows more, so the address becomes the destination, and a reload goes on there. */
  async function complete(id: string, lacksPasskey: boolean): Promise<void> {
    state.phase = 'leaving'
    const mayOfferPasskey = lacksPasskey && (await offer.possible())
    const completed = await client.completeFlow(id, { mayOfferPasskey })
    destination = completed.returnUrl ?? returnTo ?? DIRECT_LOGIN_TARGET
    offersPasskey = completed.offerPasskey
    state.notices = completed.notices
    state.serviceWaits = completed.returnUrl !== null
    if (state.notices.length === 0 && !offersPasskey) return leave()
    navigation.replace(destination)
    clearProblem()
    state.flow = null
    if (state.notices.length === 0) offerPasskey()
    else state.phase = 'notices'
  }

  /** Also the way on for somebody who confirms nothing: the notices come again with the next login. */
  function passNotices(): void {
    if (offersPasskey) offerPasskey()
    else leave()
  }

  /** The user is signed in already, so a refused or a slow confirmation keeps nobody here. */
  async function confirmNotices(): Promise<void> {
    if (state.busy) return
    state.busy = true
    const patience = new Promise<void>((resolve) => setTimeout(resolve, CONFIRMATION_MS))
    try {
      await Promise.race([account.confirmNotices(state.notices.map((it) => it.id)), patience])
    } catch {
      // They come again with the next login.
    } finally {
      state.busy = false
    }
    passNotices()
  }

  function offerPasskey(): void {
    state.phase = 'passkey-offer'
  }

  function leave(): void {
    state.phase = 'leaving'
    navigation.assign(destination)
  }

  function declinePasskey(): void {
    leave()
  }

  /** The user is signed in already, so a session that may not add a passkey only ends the offer. */
  async function acceptPasskey(): Promise<void> {
    state.busy = true
    clearProblem()
    try {
      const codes = await offer.accept()
      if (codes.length === 0) return leave()
      showCodes(codes, async () => leave())
    } catch (error) {
      if (error instanceof ApiError && (error.status === 401 || error.status === 403)) return leave()
      const trouble = troubleOf(error)
      problem(trouble.problem, trouble.retryAfter)
    } finally {
      state.busy = false
    }
  }

  function showCodes(codes: string[], next: () => Promise<void>): void {
    afterCodes = next
    state.recoveryCodes = codes
    state.phase = 'recovery-codes'
  }

  function enrolled(result: EnrolledFlow): void {
    const next: Flow = { id: result.id, step: result.step, factors: result.factors }
    showCodes(result.recoveryCodes, () => show(next))
  }

  async function codesSaved(): Promise<void> {
    const next = afterCodes
    if (next === null) return
    afterCodes = null
    state.recoveryCodes = []
    await attempt(next)
  }

  async function submit(action: (id: string) => Promise<Flow>): Promise<void> {
    const id = state.flow?.id
    if (id === undefined) return
    passkeyUsed = 'none'
    await attempt(async () => show(await action(id)))
  }

  async function enroll(action: (id: string) => Promise<EnrolledFlow>): Promise<void> {
    const id = state.flow?.id
    if (id === undefined) return
    await attempt(async () => enrolled(await action(id)))
  }

  /** For a step that needs more from the server before the user can answer, such as a challenge. */
  async function fetchFor<T>(action: (id: string) => Promise<T>): Promise<T | null> {
    const id = state.flow?.id
    if (id === undefined) return null
    let result: T | null = null
    await attempt(async () => {
      result = await action(id)
    })
    return result
  }

  /** A challenge belongs to the flow that asked for it, so its answer goes to that flow even when the page has moved on meanwhile. */
  async function submitPasskey(credentials: CredentialsContainer): Promise<void> {
    const id = state.flow?.id
    if (id === undefined) return
    await attempt(async () => {
      const { request, elsewhere } = await answerWithPasskey(credentials, await client.beginPasskeyLogin(id))
      passkeyUsed = elsewhere ? 'elsewhere' : 'here'
      await show(await client.submitPasskey(id, request))
    })
  }

  async function attempt(action: () => Promise<void>): Promise<void> {
    state.busy = true
    try {
      await action()
    } catch (error) {
      await recover(error)
    } finally {
      state.busy = false
    }
  }

  async function recover(error: unknown): Promise<void> {
    if (error instanceof ApiError && error.status === 409) {
      const id = state.flow?.id
      if (id === undefined) return fail('unexpected')
      try {
        return await show(await client.getFlow(id))
      } catch (again) {
        return again instanceof ApiError && again.status === 410 ? expire() : fail('unexpected')
      }
    }
    if (error instanceof ApiError && error.status === 410) {
      if (state.phase !== 'invitation') return expire()
      invitationFlow = null
      return problem('unexpected')
    }
    const trouble = troubleOf(error)
    problem(trouble.problem, trouble.retryAfter)
  }

  function problem(kind: Problem, retryAfter: number | null = null): void {
    if (state.phase === 'leaving' && state.flow !== null) state.phase = 'step'
    if (!KEPT_PHASES.has(state.phase)) state.phase = 'failed'
    state.problem = kind
    state.retryAfter = retryAfter
  }

  function clearProblem(): void {
    state.problem = null
    state.retryAfter = null
  }

  function expire(): void {
    state.phase = 'expired'
    state.flow = null
  }

  function fail(kind: Problem): void {
    state.phase = 'failed'
    state.problem = kind
  }

  function remember(login: string | null): void {
    state.login = login
  }

  return {
    state,
    client,
    navigation,
    restartPath,
    begin,
    beginInvitation,
    acceptInvitation,
    submit,
    submitPasskey,
    enroll,
    fetchFor,
    codesSaved,
    confirmNotices,
    passNotices,
    acceptPasskey,
    declinePasskey,
    remember,
  }
}

export type Login = ReturnType<typeof createLogin>
