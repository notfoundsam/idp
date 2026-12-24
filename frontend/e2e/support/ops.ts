import { type APIRequestContext, expect, type Page } from '@playwright/test'
import { host } from './domain'
import { linkFromMail } from './mail'
import { virtualAuthenticator } from './passkey'

export const OPS = `https://${host('ops')}`

/** The subject of the mail `worker` sends with an enrolment link, see `MailTemplates.kt`. */
export const ENROLMENT_SUBJECT = 'Enrol your passkey'

export interface OpsAnswer {
  status: number
  body: string
}

/** A call of the operator API with the session of the page, which echoes the CSRF cookie of `ops` as its UI will. */
export async function opsApi(page: Page, method: string, path: string, body?: unknown): Promise<OpsAnswer> {
  const csrf = (await page.context().cookies(OPS)).find((it) => it.name === '__Host-csrf')?.value
  const response = await page.request.fetch(`${OPS}${path}`, {
    method,
    headers: { Accept: 'application/json', ...(csrf === undefined ? {} : { 'X-CSRF-Token': csrf }) },
    data: body,
  })
  return { status: response.status(), body: await response.text() }
}

interface CreationOptions {
  challenge: string
  rpId: string
  userHandle: string
  name: string
  displayName: string
  algorithms: number[]
  excludeCredentials: string[]
  residentKey: ResidentKeyRequirement
  userVerification: UserVerificationRequirement
  attestation: AttestationConveyancePreference
}

interface RequestOptions {
  challenge: string
  rpId: string
  userVerification: UserVerificationRequirement
}

/**
 * The ceremonies run in a page of `ops`, whose origin the browser answers WebAuthn for, and the calls go through the API with the
 * cookies of the page. The functions run in the page, so each brings its own base64url.
 */
async function onOps(page: Page) {
  if (!page.url().startsWith(`${OPS}/`)) await page.goto(`${OPS}/`)
}

async function create(page: Page, options: CreationOptions): Promise<{ attestationObject: string; clientDataJson: string }> {
  return page.evaluate(async (o) => {
    const bytes = (value: string) => Uint8Array.from(atob(value.replace(/-/g, '+').replace(/_/g, '/')), (it) => it.charCodeAt(0))
    const text = (buffer: ArrayBuffer) =>
      btoa(String.fromCharCode(...new Uint8Array(buffer)))
        .replace(/\+/g, '-')
        .replace(/\//g, '_')
        .replace(/=+$/, '')
    const credential = (await navigator.credentials.create({
      publicKey: {
        challenge: bytes(o.challenge),
        rp: { id: o.rpId, name: 'ops' },
        user: { id: bytes(o.userHandle), name: o.name, displayName: o.displayName },
        pubKeyCredParams: o.algorithms.map((alg) => ({ type: 'public-key' as const, alg })),
        excludeCredentials: o.excludeCredentials.map((id) => ({ type: 'public-key' as const, id: bytes(id) })),
        authenticatorSelection: { residentKey: o.residentKey, userVerification: o.userVerification },
        attestation: o.attestation,
      },
    })) as PublicKeyCredential
    const response = credential.response as AuthenticatorAttestationResponse
    return { attestationObject: text(response.attestationObject), clientDataJson: text(response.clientDataJSON) }
  }, options)
}

interface Assertion {
  credentialId: string
  userHandle: string | null
  authenticatorData: string
  clientDataJson: string
  signature: string
}

async function get(page: Page, options: RequestOptions): Promise<Assertion> {
  return page.evaluate(async (o) => {
    const bytes = (value: string) => Uint8Array.from(atob(value.replace(/-/g, '+').replace(/_/g, '/')), (it) => it.charCodeAt(0))
    const text = (buffer: ArrayBuffer) =>
      btoa(String.fromCharCode(...new Uint8Array(buffer)))
        .replace(/\+/g, '-')
        .replace(/\//g, '_')
        .replace(/=+$/, '')
    const credential = (await navigator.credentials.get({
      publicKey: { challenge: bytes(o.challenge), rpId: o.rpId, userVerification: o.userVerification },
    })) as PublicKeyCredential
    const response = credential.response as AuthenticatorAssertionResponse
    return {
      credentialId: text(credential.rawId),
      userHandle: response.userHandle === null ? null : text(response.userHandle),
      authenticatorData: text(response.authenticatorData),
      clientDataJson: text(response.clientDataJSON),
      signature: text(response.signature),
    }
  }, options)
}

/** Enrols a passkey of the page's authenticator from the newest enrolment link mailed to [email]. */
export async function enrolOperator(page: Page, request: APIRequestContext, email: string): Promise<void> {
  const link = await linkFromMail(request, { to: email, subject: ENROLMENT_SUBJECT, path: '/enrol' })
  const token = new URL(link).hash.replace(/^#token=/, '')
  await onOps(page)
  const offered = await opsApi(page, 'POST', '/api/enrolment/options', { token })
  expect(offered.status).toBe(200)
  const attestation = await create(page, JSON.parse(offered.body) as CreationOptions)
  expect((await opsApi(page, 'POST', '/api/enrolment', { token, ...attestation })).status).toBe(204)
}

/** Logs in with a passkey of the page's authenticator, and answers with the call that finished the login. */
export async function opsLogin(page: Page): Promise<OpsAnswer> {
  await onOps(page)
  const offered = await opsApi(page, 'POST', '/api/session/options')
  expect(offered.status).toBe(200)
  return opsApi(page, 'POST', '/api/session', await get(page, JSON.parse(offered.body) as RequestOptions))
}

/**
 * An operator that `dev-tools/e2e-invitation.sh` invited before the run enrols a passkey of a new virtual authenticator and logs in.
 * Answers the operator's id.
 */
export async function signedInOperator(page: Page, request: APIRequestContext, email: string): Promise<string> {
  await virtualAuthenticator(page)
  await enrolOperator(page, request, email)
  const login = await opsLogin(page)
  expect(login.status).toBe(200)
  return (JSON.parse(login.body) as { id: string }).id
}

/** Enrols a passkey of the page's authenticator in the UI from the newest enrolment link mailed to [email], then logs in in the UI. */
export async function enrolAndLogInUi(page: Page, request: APIRequestContext, email: string): Promise<void> {
  const link = await linkFromMail(request, { to: email, subject: ENROLMENT_SUBJECT, path: '/enrol' })
  await page.goto(link)
  await page.getByTestId('enrol').click()
  await expect(page.getByTestId('enrolled')).toBeVisible()
  await page.getByTestId('to-login').click()
  await page.getByTestId('login').click()
  await expect(page.getByTestId('operator')).toBeVisible()
}

/**
 * Waits until `worker` applied the operator change [id], which its last approval scheduled for `OPS_CHANGE_DELAY` later, ten seconds
 * locally, so a test acts on its effect only once there is one.
 */
export async function changeApplied(page: Page, id: string): Promise<void> {
  await expect
    .poll(async () => (JSON.parse((await opsApi(page, 'GET', `/api/operator-changes/${id}`)).body) as { status: string }).status, {
      timeout: 60_000,
    })
    .toBe('APPROVED')
}

/** Opens a waiting request or operator change at [url] and approves it in the UI, confirmation included. */
export async function approveInUi(page: Page, url: string): Promise<void> {
  await page.goto(url)
  await page.getByTestId('approve').click()
  await page.getByRole('alertdialog').getByRole('button', { name: 'Approve' }).click()
  await expect(page.getByTestId('decision')).toHaveCount(0)
}

interface TenantForm {
  companyName: string
  subdomain: string
  contact: string
  plan: 'FREE' | 'HUB'
}

/** Submits a new tenant request in the form of the UI, and answers the id of the request the page then shows. */
export async function requestTenantInUi(page: Page, form: TenantForm): Promise<string> {
  await page.goto(`${OPS}/`)
  await page.getByTestId('new-tenant-request').click()
  await page.getByLabel('Company', { exact: true }).fill(form.companyName)
  if (form.subdomain !== '') await page.getByLabel('Subdomain', { exact: true }).fill(form.subdomain)
  await page.getByLabel('First admin', { exact: true }).fill(form.contact)
  await page.getByLabel('Plan', { exact: true }).selectOption(form.plan)
  await page.getByTestId('submit-request').click()
  await page.waitForURL(new RegExp(`^${OPS}/requests/[0-9a-f-]{36}$`))
  return new URL(page.url()).pathname.split('/').at(-1) ?? ''
}
