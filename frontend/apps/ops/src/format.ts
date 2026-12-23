import type { OpsFeature, OpsOperatorChange, OpsOperatorChangeStatus, OpsPlan, OpsRequest, OpsRequestStatus } from '@idp/api-client'
import type { BadgeVariant } from '@idp/ui'

/** Operators work across time zones, so every time reads in UTC and says so. */
export function timeOf(iso: string | null | undefined): string {
  if (iso === null || iso === undefined) return '—'
  const time = new Date(iso)
  return Number.isNaN(time.getTime()) ? '—' : `${time.toISOString().slice(0, 16).replace('T', ' ')} UTC`
}

const STATUS_VARIANTS = new Map<string, BadgeVariant>([
  ['PENDING', 'warning'],
  ['SCHEDULED', 'accent'],
  ['APPROVED', 'success'],
  ['FAILED', 'danger'],
  ['REJECTED', 'danger'],
  ['CANCELLED', 'neutral'],
  ['INVITED', 'warning'],
  ['ACTIVE', 'success'],
  ['REMOVED', 'neutral'],
  ['SUSPENDED', 'warning'],
  ['OFFBOARDING', 'danger'],
  ['DELETED', 'neutral'],
])

export const statusVariant = (status: string): BadgeVariant => STATUS_VARIANTS.get(status) ?? 'accent'

const WAITING: ReadonlySet<string> = new Set(['PENDING', 'SCHEDULED'])

/**
 * Waiting ones first, for approvals or for their time, so they are what an operator sees; otherwise the list keeps the newest first, as
 * the API answers.
 */
export function pendingFirst<T extends { status: OpsRequestStatus | OpsOperatorChangeStatus }>(items: readonly T[]): T[] {
  return [...items].sort((a, b) => Number(WAITING.has(b.status)) - Number(WAITING.has(a.status)))
}

const REQUEST_KINDS = new Map<OpsRequest['kind'], string>([
  ['CREATE', 'New tenant'],
  ['ENTITLEMENTS', 'Entitlements'],
  ['REINVITE', 'Admin re-invite'],
])

export const requestKindOf = (kind: OpsRequest['kind']) => REQUEST_KINDS.get(kind) ?? kind

const CHANGE_KINDS = new Map<OpsOperatorChange['kind'], string>([
  ['ADD', 'Add operator'],
  ['REENROL', 'Re-enrol operator'],
  ['REMOVE', 'Remove operator'],
  ['GRANT_APPROVER', 'Make approver'],
  ['REVOKE_APPROVER', 'Revoke approver'],
])

export const changeKindOf = (kind: OpsOperatorChange['kind']) => CHANGE_KINDS.get(kind) ?? kind

/** Whom a request is about: the tenant it creates or changes. */
export const requestSubjectOf = (request: OpsRequest) => request.companyName ?? request.subdomain ?? request.tenantId ?? '—'

/** Whom a change is about: the operator it targets, or the name it adds. */
export const changeSubjectOf = (change: OpsOperatorChange) => change.operatorName ?? change.displayName ?? change.operatorId ?? '—'

/** Who submitted or decided: the name of an operator, or the IAM name of a run of the CLI, which has none. */
export const whoOf = (id: string | null, name: string | null) => name ?? id ?? '—'

/** Every approval so far against the number the setting of `ops` asks for now. */
export const approvalsOf = (item: { approvals: readonly unknown[]; requiredApprovals: number }) =>
  `${item.approvals.length} of ${item.requiredApprovals}`

const FEATURE_SET = {
  CONSOLE_USERS: true,
  CUSTOM_POLICY: true,
  CUSTOM_APPS: true,
  GROUPS: true,
  OUTBOUND_SCIM: true,
  DIRECTORY_IMPORT: true,
  CUSTOM_SUBDOMAIN: true,
} as const satisfies { [K in OpsFeature]: true }

/** Every feature of the contract, which the compiler keeps complete. */
export const FEATURES = Object.keys(FEATURE_SET) as OpsFeature[]

export const PLANS: readonly OpsPlan[] = ['FREE', 'HUB']
