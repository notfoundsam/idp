import { createTransport, type ClientOptions, type Csrf } from './client'
import type { components } from './generated/ops'

type Schemas = components['schemas']

export type OpsSession = Schemas['Session']
export type OpsEnvironment = Schemas['Environment']
export type OpsLoginOptions = Schemas['LoginOptions']
export type OpsPasskeyAssertion = Schemas['PasskeyAssertion']
export type OpsEnrolmentOptions = Schemas['EnrolmentOptions']
export type OpsEnrolment = Schemas['Enrolment']
export type OpsPasskey = Schemas['Passkey']
export type OpsPasskeyAttestation = Schemas['PasskeyAttestation']
export type OpsOperator = Schemas['Operator']
export type OpsOperatorStatus = Schemas['OperatorStatus']
export type OpsOperatorChange = Schemas['OperatorChange']
export type OpsOperatorChangeBody = Schemas['OperatorChangeBody']
export type OpsOperatorChangeKind = Schemas['OperatorChangeKind']
export type OpsRequest = Schemas['Request']
export type OpsRequestStatus = Schemas['RequestStatus']
export type OpsRequestedEntitlements = Schemas['RequestedEntitlements']
export type OpsApproval = Schemas['Approval']
export type OpsTenant = Schemas['Tenant']
export type OpsTenantRequestBody = Schemas['TenantRequestBody']
export type OpsEntitlementsRequestBody = Schemas['EntitlementsRequestBody']
export type OpsPlan = Schemas['Plan']
export type OpsFeature = Schemas['Feature']
export type OpsOverrides = Schemas['Overrides']
export type OpsCreated = Schemas['RequestCreated']

/** `ops` keeps the CSRF token of Spring Security under its default names, see `contracts/openapi/ops.yaml`. */
export const OPS_CSRF: Csrf = { cookie: 'XSRF-TOKEN', header: 'X-XSRF-TOKEN' }

const statusQuery = (status?: OpsRequestStatus) => (status === undefined ? '' : `?status=${encodeURIComponent(status)}`)

export function createOpsClient(options: Omit<ClientOptions, 'csrf'>) {
  const call = createTransport({ ...options, csrf: OPS_CSRF })
  const request = (id: string, action = '') => `/api/requests/${encodeURIComponent(id)}${action}`
  const tenant = (id: string, action = '') => `/api/tenants/${encodeURIComponent(id)}${action}`
  const change = (id: string, action = '') => `/api/operator-changes/${encodeURIComponent(id)}${action}`

  return {
    getEnvironment: () => call<OpsEnvironment>('GET', '/api/environment'),
    getSession: () => call<OpsSession>('GET', '/api/session'),
    loginOptions: () => call<OpsLoginOptions>('POST', '/api/session/options'),
    login: (assertion: OpsPasskeyAssertion) => call<OpsSession>('POST', '/api/session', assertion),
    logout: () => call<undefined>('DELETE', '/api/session'),
    enrolmentOptions: (token: string) => call<OpsEnrolmentOptions>('POST', '/api/enrolment/options', { token }),
    enrol: (enrolment: OpsEnrolment) => call<undefined>('POST', '/api/enrolment', enrolment),

    listOwnPasskeys: () => call<{ passkeys: OpsPasskey[] }>('GET', '/api/me/passkeys'),
    ownPasskeyOptions: () => call<OpsEnrolmentOptions>('POST', '/api/me/passkeys/options'),
    addOwnPasskey: (attestation: OpsPasskeyAttestation) => call<OpsCreated>('POST', '/api/me/passkeys', attestation),
    removeOwnPasskey: (id: string) => call<undefined>('DELETE', `/api/me/passkeys/${encodeURIComponent(id)}`),

    listOperators: () => call<{ operators: OpsOperator[] }>('GET', '/api/operators'),
    listOperatorChanges: (status?: OpsRequestStatus) =>
      call<{ changes: OpsOperatorChange[] }>('GET', `/api/operator-changes${statusQuery(status)}`),
    submitOperatorChange: (body: OpsOperatorChangeBody) => call<OpsCreated>('POST', '/api/operator-changes', body),
    getOperatorChange: (id: string) => call<OpsOperatorChange>('GET', change(id)),
    approveOperatorChange: (id: string) => call<undefined>('POST', change(id, '/approve')),
    rejectOperatorChange: (id: string, reason: string) => call<undefined>('POST', change(id, '/reject'), { reason }),
    cancelOperatorChange: (id: string) => call<undefined>('POST', change(id, '/cancel')),

    requestTenant: (body: OpsTenantRequestBody) => call<OpsCreated>('POST', '/api/requests/tenants', body),
    requestTenantEntitlements: (id: string, body: OpsEntitlementsRequestBody) =>
      call<OpsCreated>('POST', tenant(id, '/requests/entitlements'), body),
    requestAdminReinvite: (id: string, contact: string) => call<OpsCreated>('POST', tenant(id, '/requests/admin-reinvite'), { contact }),
    listRequests: (status?: OpsRequestStatus) => call<{ requests: OpsRequest[] }>('GET', `/api/requests${statusQuery(status)}`),
    getRequest: (id: string) => call<OpsRequest>('GET', request(id)),
    approveRequest: (id: string) => call<undefined>('POST', request(id, '/approve')),
    rejectRequest: (id: string, reason: string) => call<undefined>('POST', request(id, '/reject'), { reason }),
    cancelRequest: (id: string) => call<undefined>('POST', request(id, '/cancel')),

    getTenant: (id: string) => call<OpsTenant>('GET', tenant(id)),
    suspendTenant: (id: string) => call<undefined>('POST', tenant(id, '/suspend')),
    resumeTenant: (id: string) => call<undefined>('POST', tenant(id, '/resume')),
    offboardTenant: (id: string) => call<undefined>('POST', tenant(id, '/offboarding')),
    cancelOffboarding: (id: string) => call<undefined>('DELETE', tenant(id, '/offboarding')),
  }
}

export type OpsClient = ReturnType<typeof createOpsClient>
