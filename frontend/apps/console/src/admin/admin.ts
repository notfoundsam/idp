import {
  type ActivationLinkState,
  ApiError,
  type AuditAction,
  type AuditCursor,
  type AuditEntry,
  type AuditTarget,
  type AuditTargetType,
  type Entitlements,
  type JournalKind,
  LINKS_PER_CALL,
  type Role,
  type SamlAttribute,
  type SpSettings,
  type UserEvent,
  type UserFilter,
  type UserStatus,
} from '@idp/api-client'
import type { BadgeVariant } from '@idp/ui'
import { keepPreviousData, useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import { computed, ref, watch, type Ref } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS, type ConsoleTexts, type ConsoleTranslate } from '../i18n'

export const ROLES: readonly Role[] = ['USER', 'TENANT_ADMIN']

export const USERS = ['admin', 'users'] as const
export const OVERVIEW = ['admin', 'overview'] as const
export const POLICY = ['admin', 'policy'] as const
export const SERVICE_PROVIDERS = ['admin', 'service-providers'] as const
export const GROUPS = ['admin', 'groups'] as const
export const DIRECTORY = ['admin', 'directory'] as const
export const USER_IMPORT = ['admin', 'user-import'] as const
export const SIGNING_KEYS = ['admin', 'signing-keys'] as const
export const AUDIT = ['admin', 'audit'] as const

/** Where a change of a user shows: who is in what stands on all of these pages, under the login of the user. */
export const SHOWING_USERS = [USERS, GROUPS, SERVICE_PROVIDERS] as const

/** The API takes at most this many users in one assignment or revocation. */
export const MAX_USERS_PER_CALL = 500

/** The importer refuses a larger file, so the page refuses it before sending it. */
export const MAX_METADATA_KIB = 128
export const MAX_METADATA_BYTES = MAX_METADATA_KIB * 1024

/** The API refuses a larger file of users, so the page refuses it before sending it. */
export const MAX_IMPORT_BYTES = 2 * 1024 * 1024

/** The bounds of the timeouts that the API holds the policy to. */
export const IDLE_MINUTES = { min: 5, max: 60 } as const
export const ABSOLUTE_MAX_MINUTES = 24 * 60

/** For a field that takes an email or a username: `type="email"` would refuse the latter, and a phone must not correct it. */
export const TYPED_LOGIN = { type: 'text', inputmode: 'email', autocomplete: 'off', autocapitalize: 'none', spellcheck: 'false' } as const

export const roleOf = (t: ConsoleTranslate, role: Role) => t(`role.${role}` as const)

export const statusOf = (t: ConsoleTranslate, status: UserStatus) => t(`status.${status}` as const)

export function statusBadgeOf(status: UserStatus): BadgeVariant {
  switch (status) {
    case 'INVITED':
      return 'accent'
    case 'ACTIVE':
      return 'success'
    case 'BLOCKED':
      return 'danger'
  }
}

/** The card is about [user], who is told apart from someone else who acted. */
export function actorOf(t: ConsoleTranslate, event: Pick<UserEvent, 'actorType' | 'actorId' | 'actorName'>, user: string | null = null): string {
  switch (event.actorType) {
    case 'SYSTEM':
    case 'ANONYMOUS':
      return t(`actor.${event.actorType}` as const)
    case 'PRODUCT':
      return event.actorName === null ? t('actor.unknownProduct') : t('actor.product', { name: event.actorName })
    case 'DIRECTORY':
      return event.actorName === null ? t('actor.unknownDirectory') : t('actor.directory', { name: event.actorName })
    case 'USER':
      if (event.actorId !== null && event.actorId === user) return t('actor.self')
      return event.actorName ?? t('actor.unknownUser')
  }
}

export const NAME_ID_FORMATS: readonly SpSettings['nameIdFormat'][] = ['PERSISTENT', 'EMAIL']
export const SIGNED_PARTS: readonly SpSettings['signedPart'][] = ['ASSERTION', 'RESPONSE', 'BOTH']
export const SIGNATURE_ALGORITHMS: readonly SpSettings['signatureAlgorithm'][] = ['RSA_PSS_SHA256', 'RSA_SHA256']
export const ATTRIBUTES: readonly SamlAttribute[] = ['EMAIL', 'DISPLAY_NAME', 'PHONE']
export const TARGET_TYPES: readonly AuditTargetType[] = ['USER', 'GROUP', 'SERVICE_PROVIDER', 'SIGNING_KEY', 'DIRECTORY_TOKEN', 'USER_IMPORT', 'TENANT']

export const nameIdFormatOf = (t: ConsoleTranslate, format: SpSettings['nameIdFormat']) => t(`nameId.${format}` as const)

export const signedPartOf = (t: ConsoleTranslate, part: SpSettings['signedPart']) => t(`signedPart.${part}` as const)

export const signatureAlgorithmOf = (t: ConsoleTranslate, algorithm: SpSettings['signatureAlgorithm']) => t(`algorithm.${algorithm}` as const)

export const attributeOf = (t: ConsoleTranslate, attribute: SamlAttribute) => t(`attribute.${attribute}` as const)

export const targetTypeOf = (t: ConsoleTranslate, type: AuditTargetType) => t(`target.${type}` as const)

/** A target in the query of the journal page, which a link from a card or a record sets. Half of one is no target. */
export function targetOf(type: unknown, id: unknown): AuditTarget | undefined {
  if (typeof id !== 'string' || id === '' || !TARGET_TYPES.includes(type as AuditTargetType)) return undefined
  return { type: type as AuditTargetType, id }
}

/** What a user did belongs to them as much as what was done to them. */
export const journalOf = (target: AuditTarget) => ({
  name: 'audit',
  query: target.type === 'USER' ? { person: target.id } : { targetType: target.type, targetId: target.id },
})

export const JOURNAL_KINDS: readonly JournalKind[] = [
  'SIGN_INS',
  'SIGN_IN_METHODS',
  'USERS',
  'GROUPS',
  'SERVICES',
  'DIRECTORY',
  'ORGANISATION',
  'REFUSALS',
]

/** The text of a code of the server, or [fallback] for one this release has no text for, such as an event of a newer release. */
export function codeOf(t: ConsoleTranslate, key: string, fallback: string): string {
  return Object.hasOwn(CONSOLE_TEXTS.en, key) ? t(key as 'page.loading') : fallback
}

export function actionOf(t: ConsoleTranslate, action: AuditAction, about?: string): string {
  const text = codeOf(t, `action.${action}` satisfies keyof ConsoleTexts, action)
  return about === undefined ? text : `${text}: ${about}`
}

/** The second thing a record is about, such as the service somebody got, by its name. */
export function aboutOf({ details }: AuditEntry, names: ReadonlyMap<string, string>): string | undefined {
  const id = details?.sp_id ?? details?.group_id
  return id === undefined ? undefined : names.get(id)
}

/** What narrows the audit log, as the address of its page holds it. The days are those of the browser, both included. */
export interface JournalFilter {
  target?: AuditTarget
  person?: string
  kind?: JournalKind
  from?: string
  until?: string
  reference?: string
}

/** A reference as the page of the login showed it, however it was typed. Undefined for what is none. */
export function referenceOf(typed: unknown): string | undefined {
  if (typeof typed !== 'string') return undefined
  const [, first, second] = /^([2-9A-Z]{4})[\s\u2010-\u2015-]*([2-9A-Z]{4})$/.exec(typed.normalize('NFKC').trim().toUpperCase()) ?? []
  return first === undefined ? undefined : `${first}-${second}`
}

/** The moment a day of the browser starts, [after] days later. Undefined for what is no day. */
function startOf(day: string | undefined, after = 0): string | undefined {
  const [, year, month, date] = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day ?? '') ?? []
  if (year === undefined || month === undefined || date === undefined) return undefined
  const start = new Date(Number(year), Number(month) - 1, Number(date) + after)
  return Number.isNaN(start.getTime()) ? undefined : start.toISOString()
}

export const hasStatus = (error: unknown, status: number) => error instanceof ApiError && error.status === status

export const isFull = ({ limits, usage }: Entitlements) => limits.MAX_USERS !== null && usage.MAX_USERS >= limits.MAX_USERS

/** The minutes as the field takes them, without the separators of thousands that a number in the text would get. */
export const timeoutsRefused = (t: ConsoleTranslate) =>
  t('refused.timeouts', { min: IDLE_MINUTES.min, max: IDLE_MINUTES.max, absolute: String(ABSOLUTE_MAX_MINUTES), hours: ABSOLUTE_MAX_MINUTES / 60 })

export const metadataTooLarge = (t: ConsoleTranslate) => t('refused.metadataTooLarge', { kib: MAX_METADATA_KIB })

export const STATUSES: readonly UserStatus[] = ['INVITED', 'ACTIVE', 'BLOCKED']

export function useOverview() {
  const { admin } = useConsole()
  return useQuery({ queryKey: OVERVIEW, queryFn: () => admin.getOverview() })
}

/** As many as the API gives when not asked for a number. */
export const USERS_ON_PAGE = 50

/** The page before stays while the next one is read, so the list does not jump. */
export function useUsers(filter: Ref<UserFilter>, page: Ref<number>) {
  const { admin } = useConsole()
  return useQuery({
    queryKey: computed(() => [...USERS, 'list', filter.value, page.value] as const),
    queryFn: () => admin.listUsers(filter.value, (page.value - 1) * USERS_ON_PAGE),
    placeholderData: keepPreviousData,
    refetchOnWindowFocus: false,
  })
}

/** Invited users without an email whom no link lets in yet. */
export function useAwaitingLink(enabled: () => boolean = () => true) {
  const { admin } = useConsole()
  return useQuery({
    queryKey: [...USERS, 'awaiting-link'] as const,
    queryFn: () => admin.countAwaitingLink(),
    enabled,
    refetchOnWindowFocus: false,
  })
}

/**
 * Who holds no link that works, or who holds one. [settled] is false while it is open whether the server made links for the
 * users on the page: read anew then, the list would lack them before anybody saw their links.
 */
export function useLinkUsers(state: Ref<ActivationLinkState>, page: Ref<number>, settled: () => boolean) {
  const { admin } = useConsole()
  return useQuery({
    queryKey: computed(() => [...USERS, 'links', state.value, page.value] as const),
    queryFn: () => admin.listLinkUsers(state.value, (page.value - 1) * LINKS_PER_CALL),
    refetchOnWindowFocus: settled,
    refetchOnReconnect: settled,
  })
}

export function useUserCard(id: Ref<string>) {
  const { admin } = useConsole()
  return useQuery({ queryKey: [...USERS, id] as const, queryFn: () => admin.getUser(id.value) })
}

/**
 * Read once per visit: a form filled in keeps the version it was read with, so a save over a change made meanwhile is refused with
 * `412` instead of undoing it.
 */
export function usePolicy() {
  const { admin } = useConsole()
  return useQuery({ queryKey: POLICY, queryFn: () => admin.getPolicy(), refetchOnWindowFocus: false })
}

interface VersionedQuery<R> {
  readonly data: { readonly value: R | undefined }
  readonly isFetching: { readonly value: boolean }
  refetch: () => Promise<{ data: R | undefined }>
}

/**
 * A form over something read with its version. What is cached from an earlier visit waits for the fresh read, whose version a save
 * would match. After a `412` [reload] replaces what the form held with the change of the other admin, who makes theirs again on top.
 */
export function useVersionedForm<R extends { version: string }>(
  query: VersionedQuery<R>,
  fill: (read: R) => void,
  change: (version: string) => Promise<string>,
  queryKey: () => readonly unknown[],
) {
  const queries = useQueryClient()
  const version = ref<string | null>(null)
  const saved = ref(false)

  function load(read: R) {
    fill(read)
    version.value = read.version
  }

  watch(
    () => [query.data.value, query.isFetching.value] as const,
    ([read, fetching]) => {
      if (read !== undefined && !fetching && version.value === null) load(read)
    },
    { immediate: true },
  )

  const save = useMutation({
    mutationFn: change,
    onSuccess: async (next) => {
      saved.value = true
      version.value = next
      await queries.invalidateQueries({ queryKey: queryKey(), exact: true })
    },
  })

  function submit() {
    saved.value = false
    if (version.value !== null) save.mutate(version.value)
  }

  async function reload() {
    const read = await query.refetch()
    if (read.data === undefined) return
    load(read.data)
    save.reset()
  }

  return { version, saved, save, submit, reload }
}

export function useServiceProviders() {
  const { admin } = useConsole()
  return useQuery({ queryKey: SERVICE_PROVIDERS, queryFn: () => admin.listServiceProviders() })
}

/** Read once per visit, like the policy: the settings form keeps the version it was read with. No service has the empty ID. */
export function useServiceProvider(id: Ref<string>) {
  const { admin } = useConsole()
  return useQuery({
    queryKey: [...SERVICE_PROVIDERS, id] as const,
    queryFn: () => admin.getServiceProvider(id.value),
    enabled: () => id.value !== '',
    refetchOnWindowFocus: false,
  })
}

export const assignedUsersKey = (id: string) => [...SERVICE_PROVIDERS, id, 'users'] as const

export function useAssignedUsers(id: Ref<string>) {
  const { admin } = useConsole()
  return useInfiniteQuery({
    queryKey: computed(() => assignedUsersKey(id.value)),
    queryFn: ({ pageParam }) => admin.listAssignedUsers(id.value, pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.next ?? undefined,
    refetchOnWindowFocus: false,
  })
}

export const assignedGroupsKey = (id: string) => [...SERVICE_PROVIDERS, id, 'groups'] as const

export function useAssignedGroups(id: Ref<string>) {
  const { admin } = useConsole()
  return useQuery({ queryKey: computed(() => assignedGroupsKey(id.value)), queryFn: () => admin.listAssignedGroups(id.value) })
}

export const provisioningKey = (id: string) => [...SERVICE_PROVIDERS, id, 'provisioning'] as const

/** Read again while `worker` tries the address or brings the accounts up to date. */
export function useProvisioning(id: Ref<string>) {
  const { admin } = useConsole()
  return useQuery({
    queryKey: computed(() => provisioningKey(id.value)),
    queryFn: () => admin.getProvisioning(id.value),
    refetchInterval: ({ state }) => {
      const connection = state.data?.connection ?? null
      if (connection === null) return false
      // Nobody tries a product but its sync, so one that is paused has nothing to wait for.
      if (state.data?.address === 'ADMIN' && connection.checkedAt === null && connection.problem === null) return CHECKING_MS
      return connection.enabled && connection.working ? APPLYING_MS : false
    },
  })
}

export function useGroups() {
  const { admin } = useConsole()
  return useQuery({ queryKey: GROUPS, queryFn: () => admin.listGroups() })
}

/** Read once per visit, like the policy: the form keeps the version it was read with. */
export function useGroup(id: Ref<string>) {
  const { admin } = useConsole()
  return useQuery({ queryKey: [...GROUPS, id] as const, queryFn: () => admin.getGroup(id.value), refetchOnWindowFocus: false })
}

export const groupMembersKey = (id: string) => [...GROUPS, id, 'members'] as const

export function useGroupMembers(id: Ref<string>) {
  const { admin } = useConsole()
  return useInfiniteQuery({
    queryKey: computed(() => groupMembersKey(id.value)),
    queryFn: ({ pageParam }) => admin.listGroupMembers(id.value, pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.next ?? undefined,
    refetchOnWindowFocus: false,
  })
}

export function useDirectory() {
  const { admin } = useConsole()
  return useQuery({ queryKey: DIRECTORY, queryFn: () => admin.getDirectory() })
}

const CHECKING_MS = 2_000
const APPLYING_MS = 5_000

/** Read again and again only while `worker` has something to do. A page left in the background waits until it is seen again. */
export function useUserImport() {
  const { admin } = useConsole()
  return useQuery({
    queryKey: USER_IMPORT,
    queryFn: () => admin.getLatestUserImport(),
    refetchInterval: ({ state }) => {
      switch (state.data?.status) {
        case 'CHECKING':
          return CHECKING_MS
        case 'APPLYING':
          return APPLYING_MS
        default:
          return false
      }
    },
  })
}

export function useSigningKeys() {
  const { admin } = useConsole()
  return useQuery({ queryKey: SIGNING_KEYS, queryFn: () => admin.listSigningKeys() })
}

/** Pages follow the cursor of the page before, so a record written meanwhile neither repeats nor slips between two pages. */
export function useJournal(filter: Ref<JournalFilter>) {
  const { admin } = useConsole()
  return useInfiniteQuery({
    queryKey: computed(() => [...AUDIT, filter.value] as const),
    queryFn: ({ pageParam }) => {
      const { from, until, ...rest } = filter.value
      return admin.readAuditJournal({ ...rest, after: pageParam, from: startOf(from), until: startOf(until, 1) })
    },
    initialPageParam: undefined as AuditCursor | undefined,
    getNextPageParam: (page) => page.next ?? undefined,
    refetchOnWindowFocus: false,
  })
}
