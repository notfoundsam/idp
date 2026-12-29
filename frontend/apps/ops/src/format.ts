import type { OpsCatalogChange, OpsFeature, OpsOperatorChange, OpsOperatorChangeStatus, OpsPlan, OpsRequest, OpsRequestStatus, OpsSession } from '@idp/api-client'
import type { BadgeVariant } from '@idp/ui'

/** Operators work across time zones, so every time reads in UTC and says so. */
export function timeOf(iso: string | null | undefined): string {
  if (iso === null || iso === undefined) return '—'
  const time = new Date(iso)
  return Number.isNaN(time.getTime()) ? '—' : `${time.toISOString().slice(0, 16).replace('T', ' ')} UTC`
}

const UTC_ZONES: ReadonlySet<string> = new Set(['UTC', 'Etc/UTC', 'GMT', 'Z'])

/** The same moment on the clock of [zone], the zone of the working hours, or nothing for a zone this browser does not know. */
export function zonedTimeOf(iso: string, zone: string): string | null {
  const time = new Date(iso)
  if (Number.isNaN(time.getTime())) return null
  try {
    const parts = new Intl.DateTimeFormat('en-GB', {
      timeZone: zone,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    }).formatToParts(time)
    const part = (type: Intl.DateTimeFormatPartTypes) => parts.find((it) => it.type === type)?.value ?? ''
    return `${part('year')}-${part('month')}-${part('day')} ${part('hour')}:${part('minute')} ${zone}`
  } catch {
    return null
  }
}

/** A moment in UTC, and on the clock of the working hours too unless they run in UTC. */
export function timeInZoneOf(iso: string | null | undefined, zone: string): string {
  const utc = timeOf(iso)
  if (iso === null || iso === undefined || UTC_ZONES.has(zone)) return utc
  const zoned = zonedTimeOf(iso, zone)
  return zoned === null ? utc : `${utc} (${zoned})`
}

type WorkingHours = OpsSession['workingHours']

const WEEK: readonly WorkingHours['days'][number][] = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN']

/** The window as `10:00–15:00, MON–FRI, Europe/Berlin`, a run of days as its first and last. */
export function workingHoursOf(hours: WorkingHours): string {
  const days = WEEK.filter((it) => hours.days.includes(it))
  const first = WEEK.indexOf(days[0] ?? 'MON')
  const run = days.length > 2 && days.every((it, index) => WEEK.indexOf(it) === first + index)
  const named = days.length === 7 ? 'every day' : run ? `${days[0]}–${days.at(-1)}` : days.join(', ')
  return `${hours.start}–${hours.end}, ${named}, ${hours.zone}`
}

const STATUS_VARIANTS = new Map<string, BadgeVariant>([
  ['PENDING', 'warning'],
  ['SCHEDULED', 'accent'],
  ['APPROVED', 'success'],
  ['FAILED', 'danger'],
  ['VETOED', 'danger'],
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

const CATALOG_KINDS = new Map<OpsCatalogChange['kind'], string>([
  ['REGISTER', 'Register product'],
  ['UPDATE', 'Change product'],
  ['ADD_KEY', 'Add key'],
])

export const catalogKindOf = (change: Pick<OpsCatalogChange, 'kind' | 'resume'>) =>
  change.resume ? 'Resume product' : (CATALOG_KINDS.get(change.kind) ?? change.kind)

/** The product by the name it had when the change was submitted, or the one a registration asks for. */
export const catalogSubjectOf = (change: Pick<OpsCatalogChange, 'from' | 'to'>) => (change.from ?? change.to)?.name ?? '—'

/** Whom a request is about: the tenant it creates or changes. */
export const requestSubjectOf = (request: OpsRequest) => request.companyName ?? request.subdomain ?? request.tenantId ?? '—'

/** Whom a change is about: the operator it targets, or the name it adds. */
export const changeSubjectOf = (change: OpsOperatorChange) => change.operatorName ?? change.displayName ?? change.operatorId ?? '—'

/** Who submitted or decided: the name of an operator, or the IAM name of a run of the CLI, which has none. */
export const whoOf = (id: string | null, name: string | null) => name ?? id ?? '—'

/** Every approval so far against the number the setting of `ops` asks for now. */
export const approvalsOf = (item: { approvals: readonly unknown[]; requiredApprovals: number }) =>
  `${item.approvals.length} of ${item.requiredApprovals}`

/** The approvals of a waiting item, or for a scheduled one the time it takes effect, which is what an operator waits for then. */
export const progressOf = (item: {
  status: OpsRequestStatus | OpsOperatorChangeStatus
  approvals: readonly unknown[]
  requiredApprovals: number
  effectiveAt: string | null
}) => (item.status === 'SCHEDULED' ? `Takes effect ${timeOf(item.effectiveAt)}` : approvalsOf(item))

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

const PLAN_FEATURES = { FREE: [], HUB: FEATURES } as const satisfies { [K in OpsPlan]: readonly OpsFeature[] }

export const PLANS = Object.keys(PLAN_FEATURES) as OpsPlan[]

/** What a plan brings by itself, as `Plan` of the backend has it. `ops` refuses a grant of it as redundant. */
export const planHas = (plan: OpsPlan, feature: OpsFeature) => (PLAN_FEATURES[plan] as readonly OpsFeature[]).includes(feature)
