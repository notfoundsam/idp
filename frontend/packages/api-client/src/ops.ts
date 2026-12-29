import { createTransport, type ClientOptions } from './client'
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
export type OpsPasskeyCreated = Schemas['PasskeyCreated']
export type OpsOperator = Schemas['Operator']
export type OpsOperatorStatus = Schemas['OperatorStatus']
export type OpsOperatorChange = Schemas['OperatorChange']
export type OpsOperatorChangeBody = Schemas['OperatorChangeBody']
export type OpsOperatorChangeKind = Schemas['OperatorChangeKind']
export type OpsOperatorChangeStatus = Schemas['OperatorChangeStatus']
export type OpsOperatorChangeCreated = Schemas['OperatorChangeCreated']
export type OpsProduct = Schemas['Product']
export type OpsProductSettings = Schemas['ProductSettings']
export type OpsCatalogChange = Schemas['CatalogChange']
export type OpsCatalogChangeBody = Schemas['CatalogChangeBody']
export type OpsRequest = Schemas['Request']
export type OpsRequestStatus = Schemas['RequestStatus']
export type OpsRequestedEntitlements = Schemas['RequestedEntitlements']
export type OpsApproval = Schemas['Approval']
export type OpsTenant = Schemas['Tenant']
export type OpsTenantStatus = Schemas['TenantStatus']
export type OpsTenantList = Schemas['TenantList']
export type OpsListedTenant = OpsTenantList['tenants'][number]
export type OpsRequestList = Schemas['RequestList']
export type OpsPageCursor = Schemas['PageCursor']
export type OpsTenantRequestBody = Schemas['TenantRequestBody']
export type OpsEntitlementsRequestBody = Schemas['EntitlementsRequestBody']
export type OpsPlan = Schemas['Plan']
export type OpsFeature = Schemas['Feature']
export type OpsOverrides = Schemas['Overrides']
export type OpsCreated = Schemas['RequestCreated']

const statusQuery = (status?: OpsOperatorChangeStatus) =>
  status === undefined ? '' : `?status=${encodeURIComponent(status)}`

/** What narrows the list of tenants. No [statuses] mean every status. */
export interface OpsTenantFilter {
  search?: string
  statuses?: readonly OpsTenantStatus[]
  plan?: OpsPlan
}

function withQuery(path: string, pairs: readonly (readonly [string, string | undefined])[]): string {
  const query = new URLSearchParams()
  for (const [name, value] of pairs) if (value !== undefined) query.append(name, value)
  const search = query.toString()
  return search === '' ? path : `${path}?${search}`
}

const from = (cursor?: OpsPageCursor) => Object.entries(cursor ?? {})

export function createOpsClient(options: ClientOptions) {
  const call = createTransport(options)
  const request = (id: string, action = '') => `/api/requests/${encodeURIComponent(id)}${action}`
  const tenant = (id: string, action = '') => `/api/tenants/${encodeURIComponent(id)}${action}`
  const product = (id: string, action = '') => `/api/products/${encodeURIComponent(id)}${action}`
  const catalogChange = (id: string, action = '') => `/api/catalog-changes/${encodeURIComponent(id)}${action}`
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
    addOwnPasskey: (attestation: OpsPasskeyAttestation) => call<OpsPasskeyCreated>('POST', '/api/me/passkeys', attestation),
    removeOwnPasskey: (id: string) => call<undefined>('DELETE', `/api/me/passkeys/${encodeURIComponent(id)}`),

    listOperators: () => call<{ operators: OpsOperator[] }>('GET', '/api/operators'),
    listOperatorChanges: (status?: OpsOperatorChangeStatus) =>
      call<{ changes: OpsOperatorChange[] }>('GET', `/api/operator-changes${statusQuery(status)}`),
    submitOperatorChange: (body: OpsOperatorChangeBody) => call<OpsOperatorChangeCreated>('POST', '/api/operator-changes', body),
    getOperatorChange: (id: string) => call<OpsOperatorChange>('GET', change(id)),
    approveOperatorChange: (id: string) => call<undefined>('POST', change(id, '/approve')),
    rejectOperatorChange: (id: string, reason: string) => call<undefined>('POST', change(id, '/reject'), { reason }),
    vetoOperatorChange: (id: string, reason: string) => call<undefined>('POST', change(id, '/veto'), { reason }),
    cancelOperatorChange: (id: string) => call<undefined>('POST', change(id, '/cancel')),

    listProducts: () => call<{ products: OpsProduct[] }>('GET', '/api/products'),
    getProduct: (id: string) => call<OpsProduct>('GET', product(id)),
    suspendProduct: (id: string) => call<undefined>('POST', product(id, '/suspend')),
    revokeProductKey: (id: string, kid: string) => call<undefined>('DELETE', product(id, `/keys/${encodeURIComponent(kid)}`)),
    listCatalogChanges: (status?: OpsOperatorChangeStatus) =>
      call<{ changes: OpsCatalogChange[] }>('GET', `/api/catalog-changes${statusQuery(status)}`),
    submitCatalogChange: (body: OpsCatalogChangeBody) => call<OpsOperatorChangeCreated>('POST', '/api/catalog-changes', body),
    getCatalogChange: (id: string) => call<OpsCatalogChange>('GET', catalogChange(id)),
    approveCatalogChange: (id: string) => call<undefined>('POST', catalogChange(id, '/approve')),
    rejectCatalogChange: (id: string, reason: string) => call<undefined>('POST', catalogChange(id, '/reject'), { reason }),
    vetoCatalogChange: (id: string, reason: string) => call<undefined>('POST', catalogChange(id, '/veto'), { reason }),
    cancelCatalogChange: (id: string) => call<undefined>('POST', catalogChange(id, '/cancel')),

    requestTenant: (body: OpsTenantRequestBody) => call<OpsCreated>('POST', '/api/requests/tenants', body),
    requestTenantEntitlements: (id: string, body: OpsEntitlementsRequestBody) =>
      call<OpsCreated>('POST', tenant(id, '/requests/entitlements'), body),
    requestAdminReinvite: (id: string, contact: string) => call<OpsCreated>('POST', tenant(id, '/requests/admin-reinvite'), { contact }),
    /** The first page, with every request that waits, or the one that [cursor] starts, the `next` of the page before. */
    listRequests: (status?: OpsRequestStatus, cursor?: OpsPageCursor) =>
      call<OpsRequestList>('GET', withQuery('/api/requests', [['status', status], ...from(cursor)])),
    getRequest: (id: string) => call<OpsRequest>('GET', request(id)),
    approveRequest: (id: string) => call<undefined>('POST', request(id, '/approve')),
    rejectRequest: (id: string, reason: string) => call<undefined>('POST', request(id, '/reject'), { reason }),
    vetoRequest: (id: string, reason: string) => call<undefined>('POST', request(id, '/veto'), { reason }),
    cancelRequest: (id: string) => call<undefined>('POST', request(id, '/cancel')),

    listTenants: ({ search, statuses = [], plan }: OpsTenantFilter = {}, cursor?: OpsPageCursor) =>
      call<OpsTenantList>(
        'GET',
        withQuery('/api/tenants', [['search', search], ...statuses.map((it) => ['status', it] as const), ['plan', plan], ...from(cursor)]),
      ),
    getTenant: (id: string) => call<OpsTenant>('GET', tenant(id)),
    suspendTenant: (id: string) => call<undefined>('POST', tenant(id, '/suspend')),
    resumeTenant: (id: string) => call<undefined>('POST', tenant(id, '/resume')),
    offboardTenant: (id: string) => call<undefined>('POST', tenant(id, '/offboarding')),
    cancelOffboarding: (id: string) => call<undefined>('DELETE', tenant(id, '/offboarding')),
  }
}

export type OpsClient = ReturnType<typeof createOpsClient>
