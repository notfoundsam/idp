import { expect, type BrowserContext, type Page } from '@playwright/test'
import { randomBytes } from 'node:crypto'
import { ACME } from './login'

export interface Answer {
  status: number
  body: string
}

/** Through the API with the session of the page, for what a test sets up or leaves as it found it. */
export async function api(page: Page, method: string, path: string, body?: unknown): Promise<Answer> {
  return page.evaluate(
    async ({ method, path, body }) => {
      const csrf = document.cookie
        .split('; ')
        .find((it) => it.startsWith('__Host-csrf='))
        ?.slice('__Host-csrf='.length)
      const headers = new Headers({ Accept: 'application/json', 'X-CSRF-Token': csrf ?? '' })
      if (body !== undefined) headers.set('Content-Type', 'application/json')
      const response = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
      return { status: response.status, body: await response.text() }
    },
    { method, path, body },
  )
}

/**
 * Through the API with the cookies of [context] and no page, for the cleanup after a test, which may have ended with its page
 * closed by a timeout or at another host.
 */
export async function contextApi(context: BrowserContext, method: string, path: string, body?: unknown, origin = ACME): Promise<Answer> {
  const csrf = (await context.cookies(origin)).find((it) => it.name === '__Host-csrf')?.value
  const response = await context.request.fetch(`${origin}${path}`, {
    method,
    headers: { Accept: 'application/json', 'X-CSRF-Token': csrf ?? '' },
    data: body,
  })
  return { status: response.status(), body: await response.text() }
}

/** A service of its own per test and run, so nothing an earlier run left can clash with its EntityID. */
export function metadataOf(entityId: string): string {
  return `<?xml version="1.0" encoding="UTF-8"?>
<md:EntityDescriptor xmlns:md="urn:oasis:names:tc:SAML:2.0:metadata" entityID="${entityId}">
  <md:SPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol">
    <md:AssertionConsumerService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST" Location="${entityId}/acs" index="0" isDefault="true"/>
    <md:AssertionConsumerService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST" Location="${entityId}/acs2" index="1"/>
  </md:SPSSODescriptor>
</md:EntityDescriptor>`
}

export const uniqueSp = () => {
  const suffix = randomBytes(6).toString('hex')
  return { name: `e2e ${suffix}`, entityId: `https://e2e-${suffix}.example/saml` }
}

export async function registerSp(page: Page, name: string, entityId: string): Promise<string> {
  const answer = await page.evaluate(
    async ({ name, metadata }) => {
      const csrf = document.cookie
        .split('; ')
        .find((it) => it.startsWith('__Host-csrf='))
        ?.slice('__Host-csrf='.length)
      const form = new FormData()
      form.append('name', name)
      form.append('metadata', new Blob([metadata], { type: 'text/xml' }), 'metadata.xml')
      const response = await fetch('/api/admin/service-providers', { method: 'POST', headers: { 'X-CSRF-Token': csrf ?? '' }, body: form })
      return { status: response.status, body: await response.text() }
    },
    { name, metadata: metadataOf(entityId) },
  )
  expect(answer.status).toBe(201)
  return (JSON.parse(answer.body) as { id: string }).id
}

/** Sends an invitation from the dialog of the users page, opening it unless a refused invitation left it open. */
export async function invite(page: Page, email: string, role: 'USER' | 'TENANT_ADMIN' = 'USER') {
  const dialog = page.getByRole('dialog', { name: 'Invite a user' })
  if (!(await dialog.isVisible())) await page.getByRole('button', { name: 'Invite a user' }).click()
  await dialog.getByLabel('Email', { exact: true }).fill(email)
  await dialog.getByLabel('Role', { exact: true }).selectOption(role)
  await dialog.getByRole('button', { name: 'Invite', exact: true }).click()
}

/** The ID of the user with [email], which only the whole of it finds. */
export async function userIdOf(page: Page, email: string): Promise<string | undefined> {
  const answer = await api(page, 'POST', '/api/admin/users/search', { login: email })
  expect(answer.status).toBe(200)
  return (JSON.parse(answer.body) as { users: { id: string }[] }).users[0]?.id
}

/** What an admin hands to a user without an email. */
export interface AccessLink {
  username: string
  token: string
}

/** The links that the page draws once [press] asked for them. It shows them only as QR codes, so their tokens come from the answer. */
export async function issuedLinks(page: Page, press: () => Promise<void>): Promise<AccessLink[]> {
  const [response] = await Promise.all([page.waitForResponse((it) => it.url().endsWith('/activation-links')), press()])
  expect(response.status()).toBe(200)
  return ((await response.json()) as { links: AccessLink[] }).links
}

/** Opens [link] as a phone does that scanned its QR code, and sets [password]. From an empty page, since the path alone would load nothing. */
export async function setFirstPassword(page: Page, link: AccessLink | undefined, password: string) {
  await page.goto('about:blank')
  await page.goto(`${ACME}/invite#${new URLSearchParams({ token: link?.token ?? '', login: link?.username ?? '' })}`)
  await expect(page.getByLabel('Username')).toHaveValue(link?.username ?? '')
  await page.getByLabel('New password').fill(password)
  await page.getByRole('button', { name: 'Set password' }).click()
}
