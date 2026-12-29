import {
  ApiError,
  type ClientOptions,
  type OpsClient,
  type OpsListedTenant,
  type OpsCatalogChange,
  type OpsOperator,
  type OpsOperatorChange,
  type OpsProduct,
  type OpsRequest,
  type OpsSession,
  type OpsTenant,
} from '@idp/api-client'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory } from 'vue-router'
import { createOps } from './api'
import App from './App.vue'
import { englishOnly } from './i18n'
import { createOpsRouter } from './router'

const bytes = (...values: number[]) => new Uint8Array(values).buffer

/** The working hours of the local stack, open all day every day. */
export const OPEN_HOURS: OpsSession['workingHours'] = {
  zone: 'UTC',
  start: '00:00',
  end: '24:00',
  days: ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN'],
  openNow: true,
  nextOpening: null,
}

/** Working hours of a deployed environment, closed until a Monday morning in Berlin far ahead. */
export const CLOSED_HOURS: OpsSession['workingHours'] = {
  zone: 'Europe/Berlin',
  start: '10:00',
  end: '15:00',
  days: ['MON', 'TUE', 'WED', 'THU', 'FRI'],
  openNow: false,
  nextOpening: '2099-01-05T09:00:00Z',
}

export const SESSION: OpsSession = { id: '0b4f3c1e-7a52-4d9e-9a3c-5f0e2d8b6a41', displayName: 'Olga Operator', workingHours: OPEN_HOURS }

export const LOGIN_OPTIONS = { challenge: 'AQID', rpId: 'ops.idp.test', userVerification: 'required' as const }

export const ENROLMENT_OPTIONS = {
  challenge: 'AQID',
  rpId: 'ops.idp.test',
  userHandle: 'BAU',
  name: 'olga@ops.test',
  displayName: 'Olga Operator',
  algorithms: [-7],
  excludeCredentials: [],
  residentKey: 'required' as const,
  userVerification: 'required' as const,
  attestation: 'none' as const,
}

export const refused = (status: number, error: string | null = null) => new ApiError(status, null, error)

type Answer = unknown

/**
 * A client of `ops` whose every operation answers from a queue the test fills, and which records what it was asked. Like the
 * transport, it tells [hooks] of a refusal of 401 before it throws.
 */
export function scriptedClient() {
  const answers = new Map<string, Answer[]>()
  const calls: { operation: string; args: unknown[] }[] = []
  const hooks: Pick<ClientOptions, 'onUnauthorized'> = {}

  function answer(operation: keyof OpsClient, ...values: Answer[]) {
    answers.set(operation, [...(answers.get(operation) ?? []), ...values])
  }

  const client = new Proxy({} as OpsClient, {
    get: (_, operation: string) =>
      async (...args: unknown[]) => {
        calls.push({ operation, args })
        const next = (answers.get(operation) ?? []).shift()
        if (next === undefined) throw new Error(`No answer for ${operation}`)
        if (next instanceof ApiError && next.status === 401) hooks.onUnauthorized?.()
        if (next instanceof Error) throw next
        return next === 'empty' ? undefined : next
      },
  })
  const connect = (given: Pick<ClientOptions, 'onUnauthorized'>) => {
    Object.assign(hooks, given)
    return client
  }
  return { client, answer, calls, connect }
}

/** A platform authenticator that answers every ceremony at once and records what it was asked, or refuses as a cancelled prompt. */
export function fakeCredentials(options: { cancel?: boolean } = {}) {
  const asked: { get: CredentialRequestOptions[]; create: CredentialCreationOptions[] } = { get: [], create: [] }
  const credentials = {
    get: async (request: CredentialRequestOptions) => {
      asked.get.push(request)
      if (options.cancel) throw new DOMException('The prompt was dismissed', 'NotAllowedError')
      return {
        type: 'public-key',
        rawId: bytes(1, 2),
        response: { userHandle: bytes(3), authenticatorData: bytes(4), clientDataJSON: bytes(5), signature: bytes(6) },
      }
    },
    create: async (request: CredentialCreationOptions) => {
      asked.create.push(request)
      if (options.cancel) throw new DOMException('The prompt was dismissed', 'NotAllowedError')
      return { type: 'public-key', rawId: bytes(1), response: { attestationObject: bytes(7), clientDataJSON: bytes(8) } }
    },
  } as unknown as CredentialsContainer
  return { credentials, asked }
}

export function opsWith(credentials: CredentialsContainer | null = fakeCredentials().credentials) {
  const scripted = scriptedClient()
  return { ...scripted, ops: createOps(scripted.connect, credentials) }
}

export const OTHER = { id: '5d2a9c7e-1b3f-4e8a-9c6d-2f7e1a0b3c4d', displayName: 'Anton Approver' }

/** The operators as the decision of a request or change reads them, the operator of the session an approver or not. */
export const operatorsWith = (approver: boolean) => ({
  operators: [
    operatorOf(),
    operatorOf({ id: SESSION.id, displayName: SESSION.displayName, email: 'olga@ops.test', approver, approverSince: approver ? '2026-12-01T08:00:00Z' : null }),
  ],
})

export const TENANT_ID = '9e8d7c6b-5a49-4382-9170-6f5e4d3c2b1a'

export function requestOf(overrides: Partial<OpsRequest> = {}): OpsRequest {
  return {
    id: '1a2b3c4d-5e6f-4a1b-8c9d-0e1f2a3b4c5d',
    kind: 'CREATE',
    status: 'PENDING',
    author: OTHER.id,
    authorName: OTHER.displayName,
    tenantId: null,
    companyName: 'Acme Corp',
    customerRef: 'CRM-17',
    subdomain: 'acme',
    contactMask: '***@acme.test',
    from: null,
    to: { plan: 'HUB', grants: [], overrides: {}, products: [] },
    approvals: [],
    requiredApprovals: 1,
    decidedBy: null,
    decidedByName: null,
    decidedAt: null,
    reason: null,
    createdAt: '2026-12-20T09:15:00Z',
    effectiveAt: null,
    failure: null,
    vetoedBy: null,
    vetoedByName: null,
    vetoedAt: null,
    vetoReason: null,
    ...overrides,
  }
}

export function tenantOf(overrides: Partial<OpsTenant> = {}): OpsTenant {
  return {
    id: TENANT_ID,
    name: 'Acme Corp',
    address: 'acme.idp.test',
    status: 'ACTIVE',
    provisioningStep: null,
    offboardingAfter: null,
    plan: 'FREE',
    grants: ['GROUPS'],
    overrides: { MAX_USERS: 50 },
    entitlements: { features: ['GROUPS'], limits: { MAX_USERS: 50 } },
    products: [],
    ...overrides,
  }
}

export function listedTenantOf(overrides: Partial<OpsListedTenant> = {}): OpsListedTenant {
  return {
    id: TENANT_ID,
    name: 'Acme Corp',
    address: 'acme.idp.test',
    status: 'ACTIVE',
    plan: 'FREE',
    products: ['Wiki'],
    createdAt: '2026-12-20T09:15:00Z',
    ...overrides,
  }
}

export function operatorOf(overrides: Partial<OpsOperator> = {}): OpsOperator {
  return {
    id: OTHER.id,
    displayName: OTHER.displayName,
    email: 'anton@ops.test',
    status: 'ACTIVE',
    invitedUntil: null,
    addedVia: 'BREAK_GLASS',
    createdAt: '2026-12-01T08:00:00Z',
    approver: true,
    approverSince: '2026-12-01T08:00:00Z',
    ...overrides,
  }
}

export function changeOf(overrides: Partial<OpsOperatorChange> = {}): OpsOperatorChange {
  return {
    id: '2b3c4d5e-6f70-4b1c-9d0e-1f2a3b4c5d6e',
    kind: 'ADD',
    status: 'PENDING',
    author: OTHER.id,
    authorName: OTHER.displayName,
    operatorId: null,
    operatorName: null,
    displayName: 'Nina New',
    email: 'nina@ops.test',
    approvals: [],
    requiredApprovals: 1,
    decidedBy: null,
    decidedByName: null,
    decidedAt: null,
    reason: null,
    createdAt: '2026-12-21T10:00:00Z',
    effectiveAt: null,
    failure: null,
    vetoedBy: null,
    vetoedByName: null,
    vetoedAt: null,
    vetoReason: null,
    ...overrides,
  }
}

export const PRODUCT_ID = '3c4d5e6f-7081-4c2d-8e1f-2a3b4c5d6e7f'

export const SETTINGS: OpsProduct['settings'] = {
  name: 'Wiki',
  acsUrl: 'https://wiki.test/acs',
  signingCertificates: [],
  authnRequestsSigned: false,
  attributes: ['EMAIL'],
  signedPart: 'ASSERTION',
  signatureAlgorithm: 'RSA_PSS_SHA256',
  scimUrl: null,
}

export function productOf(overrides: Partial<OpsProduct> = {}): OpsProduct {
  return {
    id: PRODUCT_ID,
    entityId: 'https://wiki.test/saml',
    settings: SETTINGS,
    keys: [{ kid: 'first-key', addedAt: '2026-12-20T08:00:00Z' }],
    suspendedAt: null,
    createdAt: '2026-12-20T08:00:00Z',
    ...overrides,
  }
}

export function catalogChangeOf(overrides: Partial<OpsCatalogChange> = {}): OpsCatalogChange {
  return {
    id: '4d5e6f70-8192-4d3e-9f20-3b4c5d6e7f80',
    kind: 'UPDATE',
    status: 'PENDING',
    author: OTHER.id,
    authorName: OTHER.displayName,
    productId: PRODUCT_ID,
    entityId: null,
    from: SETTINGS,
    to: { ...SETTINGS, acsUrl: 'https://wiki.test/v2/acs' },
    kid: null,
    resume: false,
    approvals: [],
    requiredApprovals: 1,
    decidedBy: null,
    decidedByName: null,
    decidedAt: null,
    reason: null,
    createdAt: '2026-12-21T10:00:00Z',
    effectiveAt: null,
    failure: null,
    vetoedBy: null,
    vetoedByName: null,
    vetoedAt: null,
    vetoReason: null,
    ...overrides,
  }
}

/** The app at [path] of a memory history, with the environment read; a session or a refusal of it is for the test to answer. */
export async function opsAt(path: string, options: { credentials?: CredentialsContainer | null; token?: string | null } = {}) {
  const setup = opsWith(options.credentials === undefined ? fakeCredentials().credentials : options.credentials)
  setup.answer('getEnvironment', { label: 'staging' })
  const router = createOpsRouter(createMemoryHistory())
  return {
    ...setup,
    router,
    called: (operation: keyof OpsClient) => setup.calls.filter((it) => it.operation === operation),
    async start() {
      await router.push(path)
      await router.isReady()
      const wrapper = mount(App, {
        props: { ops: setup.ops, token: options.token ?? null },
        global: { plugins: [router, englishOnly()] },
        attachTo: document.body,
      })
      await settle()
      return wrapper
    },
  }
}

/** The app of an operator signed in as [SESSION] at [path], inside the working hours unless [options] give others. */
export async function signedInAt(
  path: string,
  options: { credentials?: CredentialsContainer | null; hours?: OpsSession['workingHours'] } = {},
) {
  const page = await opsAt(path, options)
  page.answer('getSession', { ...SESSION, workingHours: options.hours ?? OPEN_HOURS })
  return page
}

/** Pages resolve over several ticks. */
export async function settle() {
  for (let i = 0; i < 5; i++) {
    await flushPromises()
    await new Promise((resolve) => setTimeout(resolve, 0))
  }
}

/** The menus and dialogs render outside the app, at the end of the body. */
export const inBody = <E extends Element = HTMLElement>(selector: string) => [...document.body.querySelectorAll<E>(selector)]

export const bodyButton = (name: string) => inBody<HTMLButtonElement>('button').find((it) => it.textContent?.trim() === name)

export async function clickInBody(name: string) {
  const found = bodyButton(name)
  if (found === undefined) throw new Error(`No button "${name}" in ${document.body.textContent}`)
  found.click()
  await settle()
}

export async function clickTestId(testId: string) {
  const found = document.body.querySelector<HTMLElement>(`[data-testid="${testId}"]`)
  if (found === null) throw new Error(`No ${testId} in ${document.body.textContent}`)
  found.click()
  await settle()
}

export function fill(selector: string, value: string) {
  const found = document.body.querySelector<HTMLInputElement>(selector)
  if (found === null) throw new Error(`No ${selector} in ${document.body.textContent}`)
  found.value = value
  found.dispatchEvent(new Event('input', { bubbles: true }))
  found.dispatchEvent(new Event('change', { bubbles: true }))
}

export async function submitForm(selector: string) {
  const found = document.body.querySelector<HTMLFormElement>(selector)
  if (found === null) throw new Error(`No ${selector} in ${document.body.textContent}`)
  found.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
  await settle()
}

const press = (target: Element | null | undefined, key: string) =>
  target?.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }))

/** Opens the menu that [label] names from the keyboard and picks the item [item], as a user would. */
export async function chooseFrom(label: string, item: string) {
  const trigger = inBody<HTMLButtonElement>(`button[aria-label="${label}"]`)[0]
  if (trigger === undefined) throw new Error(`No menu "${label}" in ${document.body.textContent}`)
  trigger.focus()
  press(trigger, 'Enter')
  await flushPromises()
  const found = inBody('[role="menuitem"]').find((it) => it.textContent?.trim() === item)
  if (found === undefined) throw new Error(`No item "${item}" in the menu "${label}"`)
  found.focus()
  press(found, 'Enter')
  await settle()
}

export const text = () => document.body.textContent ?? ''

/** Clicks [name] in the open confirmation or dialog, whose trigger may bear the same name. */
export async function clickInDialog(name: string) {
  const found = inBody<HTMLButtonElement>('[role="alertdialog"] button, [role="dialog"] button').find((it) => it.textContent?.trim() === name)
  if (found === undefined) throw new Error(`No button "${name}" in a dialog of ${document.body.textContent}`)
  found.click()
  await settle()
}

export const dialogText = () => inBody('[role="alertdialog"], [role="dialog"]').map((it) => it.textContent ?? '').join(' ')
