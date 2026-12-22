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
  const csrf = (await page.context().cookies(OPS)).find((it) => it.name === 'XSRF-TOKEN')?.value
  const response = await page.request.fetch(`${OPS}${path}`, {
    method,
    headers: { Accept: 'application/json', ...(csrf === undefined ? {} : { 'X-XSRF-TOKEN': csrf }) },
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
 * Until `ops` serves pages, any document of its origin will do for the ceremonies: the browser answers WebAuthn there, and the calls
 * go through the API with the cookies of the page. The functions run in the page, so each brings its own base64url.
 */
async function onOps(page: Page) {
  if (!page.url().startsWith(`${OPS}/`)) await page.goto(`${OPS}/api/environment`)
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
