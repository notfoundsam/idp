import { ApiError, createTransport, type ClientOptions } from './client'
import type { components } from './generated/admin'

type Schemas = components['schemas']

export type Role = Schemas['Role']
export type UserStatus = Schemas['UserStatus']
export type ActivationLinkState = Schemas['ActivationLinkState']
export type FoundUser = Schemas['FoundUser']
export type UserCard = Schemas['UserCard']
export type UserEvent = Schemas['UserEvent']
export type AssignedServiceProvider = Schemas['AssignedServiceProvider']
export type InvitationRequest = Schemas['InvitationRequest']
export type InvitedUser = Schemas['InvitedUser']
export type AccessLink = Schemas['AccessLink']
export type Policy = Schemas['Policy']
export type ServiceProviderSummary = Schemas['ServiceProviderSummary']
export type ServiceProvider = Schemas['ServiceProvider']
export type SpSettings = Schemas['SpSettings']
export type SamlAttribute = SpSettings['attributes'][number]
export type ListedUser = Schemas['ListedUser']
export type AssignedUsers = Schemas['AssignedUsers']
export type Users = Schemas['Users']
export type GroupSummary = Schemas['GroupSummary']
export type Group = Schemas['Group']
export type GroupMembers = Schemas['GroupMembers']
export type GroupRequest = Schemas['GroupRequest']
export type Directory = Schemas['Directory']
export type DirectoryToken = Schemas['DirectoryToken']
export type DirectoryTokenRequest = Schemas['DirectoryTokenRequest']
export type CreatedDirectoryToken = Schemas['CreatedDirectoryToken']
export type UserImport = Schemas['UserImport']
export type UserImportReport = Schemas['UserImportReport']
export type UserImportIssue = Schemas['UserImportIssue']
export type Provisioning = Schemas['Provisioning']
export type ProvisioningState = Schemas['ProvisioningState']
export type ProvisioningConnection = Schemas['ProvisioningConnection']
export type AccountProblem = Schemas['AccountProblem']
export type SigningKey = Schemas['SigningKey']
export type AuditTargetType = Schemas['AuditTargetType']
export type AuditAction = Schemas['AuditAction']
export type AuditEntry = Schemas['AuditEntry']
export type JournalKind = Schemas['JournalKind']
export type Overview = Schemas['Overview']
export type AuditCursor = Schemas['AuditCursor']
export type AuditJournal = Schemas['AuditJournal']
export type Entitlements = Schemas['Entitlements']
export type Feature = Schemas['Feature']

export const PRECONDITION_FAILED = 412
export const FEATURE_REQUIRED: Schemas['FeatureRequired']['error'] = 'feature_required'
export const USER_LIMIT_REACHED: Schemas['UserLimitReached']['error'] = 'user_limit_reached'

/** The plan of the tenant lacks the feature of the call, maybe since a downgrade the page has not seen yet. */
export function lacksFeature(error: unknown): boolean {
  return error instanceof ApiError && error.status === 403 && error.error === FEATURE_REQUIRED
}

export function reachedUserLimit(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409 && error.error === USER_LIMIT_REACHED
}

/** The policy as read, with the version a save sends back in `If-Match`. */
export interface VersionedPolicy {
  policy: Policy
  version: string
}

/** A Service Provider as read, with the version of its settings a save sends back in `If-Match`. */
export interface VersionedServiceProvider {
  serviceProvider: ServiceProvider
  version: string
}

/** A group as read, with the version a change sends back in `If-Match`. */
export interface VersionedGroup {
  group: Group
  version: string
}

export interface AuditTarget {
  type: AuditTargetType
  id: string
}

/** A page of the journal: the first one without [after], the next one from the `next` of the page before. */
export interface JournalQuery {
  after?: AuditCursor
  target?: AuditTarget
  /** What this user did and what was done to them. */
  person?: string
  kind?: JournalKind
  /** ISO times, the first included and the last not. */
  from?: string
  until?: string
  /** What the page of a refused or failed login showed the user. */
  reference?: string
}

function journalPath({ after, target, person, kind, from, until, reference }: JournalQuery): string {
  const query = new URLSearchParams()
  if (after !== undefined) {
    query.set('before', after.before)
    query.set('beforeId', after.beforeId)
  }
  if (target !== undefined) {
    query.set('targetType', target.type)
    query.set('targetId', target.id)
  }
  if (person !== undefined) query.set('personId', person)
  if (kind !== undefined) query.set('kind', kind)
  if (from !== undefined) query.set('from', from)
  if (until !== undefined) query.set('until', until)
  if (reference !== undefined) query.set('reference', reference)
  const search = query.toString()
  return search === '' ? '/api/admin/audit' : `/api/admin/audit?${search}`
}

/** What narrows the list of users. A service means everybody who gets in, also through a group. */
export interface UserFilter {
  role?: Role
  status?: UserStatus
  groupId?: string
  serviceProviderId?: string
  /** Keeps the invited without an email alone. */
  activationLink?: ActivationLinkState
}

function usersUrl(filter: UserFilter, offset: number, limit?: number): string {
  const query = new URLSearchParams()
  for (const [name, value] of Object.entries(filter)) if (value !== undefined) query.set(name, value)
  if (limit !== undefined) query.set('limit', String(limit))
  if (offset > 0) query.set('offset', String(offset))
  const search = query.toString()
  return search === '' ? '/api/admin/users' : `/api/admin/users?${search}`
}

/** As many links as one call issues, and as many users as one page of a list holds. */
export const LINKS_PER_CALL = 100

export function createAdminClient(options: ClientOptions) {
  const call = createTransport(options)
  const user = (id: string, action = '') => `/api/admin/users/${encodeURIComponent(id)}${action}`
  const sp = (id: string, action = '') => `/api/admin/service-providers/${encodeURIComponent(id)}${action}`

  const group = (id: string, action = '') => `/api/admin/groups/${encodeURIComponent(id)}${action}`

  return {
    /** [offset] skips the users of the pages before. */
    listUsers: (filter: UserFilter = {}, offset = 0) => call<Schemas['Users']>('GET', usersUrl(filter, offset)),
    /** As many users as one call makes links for. */
    listLinkUsers: (activationLink: ActivationLinkState, offset = 0) =>
      call<Schemas['Users']>('GET', usersUrl({ activationLink }, offset, LINKS_PER_CALL)),
    countAwaitingLink: async () => (await call<Schemas['Users']>('GET', usersUrl({ activationLink: 'MISSING' }, 0, 1))).total,
    /** By the whole email or username. */
    searchUsers: async (login: string) => (await call<Schemas['UserSearch']>('POST', '/api/admin/users/search', { login })).users,
    inviteUser: (request: InvitationRequest) => call<InvitedUser>('POST', '/api/admin/users', request),
    getUser: (id: string) => call<UserCard>('GET', user(id)),
    resendInvitation: (id: string) => call<undefined>('POST', user(id, '/invitation')),
    /** The answer alone holds the tokens. One user who may not have a link refuses all of them. */
    issueActivationLinks: async (userIds: string[]) =>
      (await call<Schemas['AccessLinks']>('POST', '/api/admin/users/activation-links', { userIds })).links,
    /** The answer alone holds the token. */
    issueResetLink: (id: string) => call<AccessLink>('POST', user(id, '/reset-link')),
    changeRole: (id: string, role: Role) => call<undefined>('PUT', user(id, '/role'), { role }),
    /** Null takes the username away, which only a user with an email can do without. */
    changeUsername: (id: string, username: string | null) => call<undefined>('PUT', user(id, '/username'), { username }),
    removeUserEmail: (id: string) => call<undefined>('DELETE', user(id, '/email')),
    blockUser: (id: string) => call<undefined>('POST', user(id, '/block')),
    unblockUser: (id: string) => call<undefined>('POST', user(id, '/unblock')),
    resetMfa: (id: string) => call<undefined>('POST', user(id, '/mfa-reset')),
    eraseUser: (id: string) => call<undefined>('DELETE', user(id)),
    endUserSessions: (id: string) => call<undefined>('DELETE', user(id, '/sessions')),
    endAllSessions: () => call<undefined>('DELETE', '/api/admin/sessions'),
    getEntitlements: () => call<Entitlements>('GET', '/api/admin/entitlements'),
    getPolicy: async (): Promise<VersionedPolicy> => {
      const { body, etag } = await call.exchange<Policy>('GET', '/api/admin/policy')
      if (etag === null) throw new Error('The policy came without its version')
      return { policy: body, version: etag }
    },
    /** Answers the new version, or `412` when someone saved the policy since [version] was read. */
    savePolicy: async (policy: Policy, version: string): Promise<string> => {
      const { etag } = await call.exchange<undefined>('PUT', '/api/admin/policy', policy, { 'If-Match': version })
      if (etag === null) throw new Error('The saved policy came without its version')
      return etag
    },
    /** Answers the new version, or `412` when someone saved the policy since [version] was read. */
    resetPolicy: async (version: string): Promise<string> => {
      const { etag } = await call.exchange<undefined>('POST', '/api/admin/policy/reset', undefined, { 'If-Match': version })
      if (etag === null) throw new Error('The reset policy came without its version')
      return etag
    },
    listServiceProviders: async () =>
      (await call<Schemas['ServiceProviderList']>('GET', '/api/admin/service-providers')).serviceProviders,
    /** Sends only the content of [metadata] under a fixed file name, since the server never reads the one the browser has. */
    registerServiceProvider: async (name: string, metadata: Blob) => {
      const form = new FormData()
      form.append('name', name)
      form.append('metadata', metadata, 'metadata.xml')
      return (await call<Schemas['Created']>('POST', '/api/admin/service-providers', form)).id
    },
    getServiceProvider: async (id: string): Promise<VersionedServiceProvider> => {
      const { body, etag } = await call.exchange<ServiceProvider>('GET', sp(id))
      if (etag === null) throw new Error('The Service Provider came without the version of its settings')
      return { serviceProvider: body, version: etag }
    },
    /** Answers the new version, or `412` when someone saved the settings since [version] was read. */
    saveServiceProviderSettings: async (id: string, settings: SpSettings, version: string): Promise<string> => {
      const { etag } = await call.exchange<undefined>('PUT', sp(id, '/settings'), settings, { 'If-Match': version })
      if (etag === null) throw new Error('The saved settings came without their version')
      return etag
    },
    removeServiceProvider: (id: string) => call<undefined>('DELETE', sp(id)),
    listAssignedUsers: (id: string, after?: string) =>
      call<AssignedUsers>('GET', sp(id, after === undefined ? '/users' : `/users?after=${encodeURIComponent(after)}`)),
    assignUsers: (id: string, userIds: string[]) => call<undefined>('POST', sp(id, '/users'), { userIds }),
    unassignUsers: (id: string, userIds: string[]) => call<undefined>('POST', sp(id, '/users/removal'), { userIds }),
    listGroups: async () => (await call<Schemas['Groups']>('GET', '/api/admin/groups')).groups,
    createGroup: async (request: GroupRequest) => (await call<Schemas['Created']>('POST', '/api/admin/groups', request)).id,
    getGroup: async (id: string): Promise<VersionedGroup> => {
      const { body, etag } = await call.exchange<Group>('GET', group(id))
      if (etag === null) throw new Error('The group came without its version')
      return { group: body, version: etag }
    },
    /** Answers the new version, or `412` when someone changed the group since [version] was read. */
    changeGroup: async (id: string, request: GroupRequest, version: string): Promise<string> => {
      const { etag } = await call.exchange<undefined>('PUT', group(id), request, { 'If-Match': version })
      if (etag === null) throw new Error('The changed group came without its version')
      return etag
    },
    deleteGroup: (id: string) => call<undefined>('DELETE', group(id)),
    /** The first page without [after], the next one from the `next` of the page before. */
    listGroupMembers: (id: string, after?: string) =>
      call<GroupMembers>('GET', group(id, after === undefined ? '/members' : `/members?after=${encodeURIComponent(after)}`)),
    addGroupMembers: (id: string, userIds: string[]) => call<undefined>('POST', group(id, '/members'), { userIds }),
    removeGroupMembers: (id: string, userIds: string[]) => call<undefined>('POST', group(id, '/members/removal'), { userIds }),
    listAssignedGroups: async (id: string) => (await call<Schemas['Groups']>('GET', sp(id, '/groups'))).groups,
    assignGroups: (id: string, groupIds: string[]) => call<undefined>('POST', sp(id, '/groups'), { groupIds }),
    unassignGroups: (id: string, groupIds: string[]) => call<undefined>('POST', sp(id, '/groups/removal'), { groupIds }),
    getProvisioning: (id: string) => call<Provisioning>('GET', sp(id, '/provisioning')),
    connectProvisioning: (id: string, request: ProvisioningConnection) => call<undefined>('PUT', sp(id, '/provisioning'), request),
    checkProvisioning: (id: string) => call<undefined>('POST', sp(id, '/provisioning/check')),
    activateProvisioning: (id: string) => call<undefined>('POST', sp(id, '/provisioning/activation')),
    pauseProvisioning: (id: string) => call<undefined>('POST', sp(id, '/provisioning/pause')),
    syncProvisioning: (id: string) => call<undefined>('POST', sp(id, '/provisioning/sync')),
    removeProvisioning: (id: string) => call<undefined>('DELETE', sp(id, '/provisioning')),
    getDirectory: () => call<Directory>('GET', '/api/admin/directory'),
    /** The answer alone holds the value of the token. */
    createDirectoryToken: (request: DirectoryTokenRequest) => call<CreatedDirectoryToken>('POST', '/api/admin/directory/tokens', request),
    revokeDirectoryToken: (id: string) => call<undefined>('DELETE', `/api/admin/directory/tokens/${encodeURIComponent(id)}`),
    disconnectDirectory: () => call<undefined>('POST', '/api/admin/directory/disconnection'),
    /** Null when the tenant had no import in the last 30 days. */
    getLatestUserImport: async () => (await call<Schemas['LatestUserImport']>('GET', '/api/admin/user-imports')).latest,
    /** Under a fixed file name, as the metadata of a Service Provider. */
    uploadUserImport: async (file: Blob) => {
      const form = new FormData()
      form.append('file', file, 'users.csv')
      return (await call<Schemas['Created']>('POST', '/api/admin/user-imports', form)).id
    },
    startUserImport: (id: string) => call<undefined>('POST', `/api/admin/user-imports/${encodeURIComponent(id)}/confirmation`),
    cancelUserImport: (id: string) => call<undefined>('POST', `/api/admin/user-imports/${encodeURIComponent(id)}/cancellation`),
    listSigningKeys: async () => (await call<Schemas['SigningKeys']>('GET', '/api/admin/signing-keys')).keys,
    startKeyRotation: async () => (await call<Schemas['Created']>('POST', '/api/admin/signing-keys/rotation')).id,
    completeKeyRotation: () => call<undefined>('POST', '/api/admin/signing-keys/rotation/completion'),
    getOverview: () => call<Overview>('GET', '/api/admin/overview'),
    readAuditJournal: (query: JournalQuery = {}) => call<AuditJournal>('GET', journalPath(query)),
  }
}

export type AdminClient = ReturnType<typeof createAdminClient>
