import type { components } from './generated/auth'

type Schemas = components['schemas']

export type Flow = Schemas['Flow']
export type EnrolledFlow = Schemas['EnrolledFlow']
export type Step = Schemas['Step']
export type Factor = Schemas['Factor']
export type Completed = Schemas['Completed']
export type Notice = Schemas['Notice']
export type CompleteFlowRequest = Schemas['CompleteFlowRequest']
export type TotpEnrollment = Schemas['TotpEnrollment']
export type PasskeyLoginOptions = Schemas['PasskeyLoginOptions']
export type PasskeyLoginRequest = Schemas['PasskeyLoginRequest']
export type PasskeyEnrollmentOptions = Schemas['PasskeyEnrollmentOptions']
export type PasskeyEnrollmentRequest = Schemas['PasskeyEnrollmentRequest']
export type StartFlowRequest = Schemas['StartFlowRequest']
export type DeviceProof = Schemas['DeviceProof']
export type DevicePasskeyOptions = Schemas['DevicePasskeyOptions']
export type DevicePasskeyRequest = Schemas['DevicePasskeyRequest']
export type DeviceAdded = Schemas['DeviceAdded']
export type RefusedLogin = Schemas['RefusedLogin']

export const UPGRADE_REQUIRED = 426

/** The reason of a `429` when the budget a tenant gives the devices none of its users logged in from ran out. */
export const NEW_DEVICE_LIMITED: Schemas['NewDeviceLimited']['error'] = 'new_device_limited'

/** The cookie that holds the CSRF token of a session, and the header a call that changes something echoes it in. */
const CSRF_COOKIE = '__Host-csrf'
const CSRF_HEADER = 'X-CSRF-Token'
const UNAUTHORIZED = 401

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly retryAfter: number | null,
    readonly error: string | null = null,
  ) {
    super(`The API answered ${status}`)
    this.name = 'ApiError'
  }
}

export interface ClientOptions {
  version: string
  fetch?: typeof fetch
  cookies?: () => string
  onAppVersion?: (version: string) => void
  onUpgradeRequired?: () => void
  /** Told before a call that met no session, or an ended one, fails. */
  onUnauthorized?: () => void
}

function cookie(cookies: string, name: string): string | null {
  for (const pair of cookies.split(';')) {
    const separator = pair.indexOf('=')
    if (separator > 0 && pair.slice(0, separator).trim() === name) return pair.slice(separator + 1).trim()
  }
  return null
}

function retryAfterOf(response: Response): number | null {
  const header = response.headers.get('Retry-After')
  const seconds = header === null ? NaN : Number(header)
  return Number.isInteger(seconds) && seconds >= 0 ? seconds : null
}

/** A refusal names its reason only in a JSON body, such as `reauthentication_required`. */
async function errorOf(response: Response): Promise<string | null> {
  if (!(response.headers.get('Content-Type') ?? '').startsWith('application/json')) return null
  try {
    const body: unknown = await response.json()
    if (typeof body === 'object' && body !== null && 'error' in body && typeof body.error === 'string') return body.error
  } catch {
    return null
  }
  return null
}

export type Method = 'GET' | 'POST' | 'PUT' | 'DELETE'

/** An answer with the version of the resource in `ETag`, null when the server sent none. */
export interface Exchanged<T> {
  body: T
  etag: string | null
}

export function createTransport(options: ClientOptions) {
  const send = options.fetch ?? ((input, init) => globalThis.fetch(input, init))
  const cookies = options.cookies ?? (() => document.cookie)

  async function exchange<T>(method: Method, path: string, body?: unknown, extra?: HeadersInit): Promise<Exchanged<T>> {
    const headers = new Headers(extra)
    headers.set('Accept', 'application/json')
    headers.set('X-Client-Version', options.version)
    if (method !== 'GET') {
      const token = cookie(cookies(), CSRF_COOKIE)
      if (token !== null) headers.set(CSRF_HEADER, token)
    }
    const init: RequestInit = { method, headers, credentials: 'same-origin', cache: 'no-store' }
    if (body instanceof FormData) {
      // The browser sets the multipart Content-Type itself, with the boundary of the parts.
      init.body = body
    } else if (body !== undefined) {
      headers.set('Content-Type', 'application/json')
      init.body = JSON.stringify(body)
    }
    const response = await send(path, init)
    const appVersion = response.headers.get('X-App-Version')
    if (appVersion !== null) options.onAppVersion?.(appVersion)
    if (response.status === UPGRADE_REQUIRED) options.onUpgradeRequired?.()
    if (response.status === UNAUTHORIZED) options.onUnauthorized?.()
    if (!response.ok) throw new ApiError(response.status, retryAfterOf(response), await errorOf(response))
    const etag = response.headers.get('ETag')
    if (response.status === 202 || response.status === 204) return { body: undefined as T, etag }
    return { body: (await response.json()) as T, etag }
  }

  async function call<T>(method: Method, path: string, body?: unknown): Promise<T> {
    return (await exchange<T>(method, path, body)).body
  }

  return Object.assign(call, { exchange })
}

export function createClient(options: ClientOptions) {
  const call = createTransport(options)
  const flow = (id: string, action = '') => `/api/flows/${encodeURIComponent(id)}${action}`

  return {
    startFlow: (request: StartFlowRequest = {}) => call<Flow>('POST', '/api/flows', request),
    getFlow: (id: string) => call<Flow>('GET', flow(id)),
    submitLogin: (id: string, login: string) => call<Flow>('POST', flow(id, '/login'), { login }),
    submitPassword: (id: string, password: string) => call<Flow>('POST', flow(id, '/password'), { password }),
    acceptInvitation: (id: string, token: string, password: string) =>
      call<Flow>('POST', flow(id, '/invitation'), { token, password }),
    submitTotp: (id: string, code: string) => call<Flow>('POST', flow(id, '/totp'), { code }),
    submitRecoveryCode: (id: string, code: string) => call<Flow>('POST', flow(id, '/recovery-code'), { code }),
    beginPasskeyLogin: (id: string) => call<PasskeyLoginOptions>('POST', flow(id, '/passkey/options')),
    submitPasskey: (id: string, answer: PasskeyLoginRequest) => call<Flow>('POST', flow(id, '/passkey'), answer),
    beginTotpEnrollment: (id: string) => call<TotpEnrollment>('POST', flow(id, '/enrollment/totp')),
    confirmTotpEnrollment: (id: string, code: string) =>
      call<EnrolledFlow>('POST', flow(id, '/enrollment/totp/confirmation'), { code }),
    beginPasskeyEnrollment: (id: string) => call<PasskeyEnrollmentOptions>('POST', flow(id, '/enrollment/passkey/options')),
    finishPasskeyEnrollment: (id: string, answer: PasskeyEnrollmentRequest) =>
      call<EnrolledFlow>('POST', flow(id, '/enrollment/passkey'), answer),
    completeFlow: (id: string, request: CompleteFlowRequest = {}) => call<Completed>('POST', flow(id, '/complete'), request),
    beginDevicePasskey: (proof: DeviceProof) => call<DevicePasskeyOptions>('POST', '/api/device/passkey/options', proof),
    finishDevicePasskey: (request: DevicePasskeyRequest) => call<DeviceAdded>('POST', '/api/device/passkey', request),
    requestPasswordReset: (login: string) => call<undefined>('POST', '/api/password-reset', { login }),
    confirmPasswordReset: (token: string, password: string) =>
      call<undefined>('POST', '/api/password-reset/confirmation', { token, password }),
    confirmEmailChange: (token: string) => call<undefined>('POST', '/api/email-change/confirmation', { token }),
    getRefusedLogin: (application: string) => call<RefusedLogin>('GET', `/api/refused-logins/${encodeURIComponent(application)}`),
    /** Of `account.yaml`, for somebody who wants to sign in as another user. */
    logout: () => call<undefined>('POST', '/api/account/logout'),
  }
}

export type Client = ReturnType<typeof createClient>
