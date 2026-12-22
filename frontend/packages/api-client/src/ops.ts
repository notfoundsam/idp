import { createTransport, type ClientOptions, type Csrf } from './client'
import type { components } from './generated/ops'

type Schemas = components['schemas']

export type OpsSession = Schemas['Session']
export type OpsEnvironment = Schemas['Environment']
export type OpsLoginOptions = Schemas['LoginOptions']
export type OpsPasskeyAssertion = Schemas['PasskeyAssertion']
export type OpsEnrolmentOptions = Schemas['EnrolmentOptions']
export type OpsEnrolment = Schemas['Enrolment']

/** `ops` keeps the CSRF token of Spring Security under its default names, see `contracts/openapi/ops.yaml`. */
export const OPS_CSRF: Csrf = { cookie: 'XSRF-TOKEN', header: 'X-XSRF-TOKEN' }

export function createOpsClient(options: Omit<ClientOptions, 'csrf'>) {
  const call = createTransport({ ...options, csrf: OPS_CSRF })

  return {
    getEnvironment: () => call<OpsEnvironment>('GET', '/api/environment'),
    getSession: () => call<OpsSession>('GET', '/api/session'),
    loginOptions: () => call<OpsLoginOptions>('POST', '/api/session/options'),
    login: (assertion: OpsPasskeyAssertion) => call<OpsSession>('POST', '/api/session', assertion),
    logout: () => call<undefined>('DELETE', '/api/session'),
    enrolmentOptions: (token: string) => call<OpsEnrolmentOptions>('POST', '/api/enrolment/options', { token }),
    enrol: (enrolment: OpsEnrolment) => call<undefined>('POST', '/api/enrolment', enrolment),
  }
}

export type OpsClient = ReturnType<typeof createOpsClient>
