import type { APIRequestContext, Page } from '@playwright/test'
import { expect } from '@playwright/test'
import { api } from './admin'
import { ACME } from './login'

/** The services of the compose network that take accounts, which only `worker` and this container reach, see dev-tools/README.md. */
export const SERVICE = 'http://scim:8080/scim/v2'
export const SERVICE_TOKEN = 'local-scim-token'
/** The product `Handbook` there, which takes tokens of the IdP alone. */
export const HANDBOOK = 'http://scim:8080/handbook'

export interface Account {
  id: string
  userName: string
  active: boolean
  externalId: string
}

const local = { headers: { Authorization: `Bearer ${SERVICE_TOKEN}` } }

export async function accountOf(request: APIRequestContext, email: string): Promise<Account | null> {
  const answer = await request.get(`${SERVICE}/Users?filter=${encodeURIComponent(`userName eq "${email}"`)}`, local)
  return ((await answer.json()) as { Resources: Account[] }).Resources[0] ?? null
}

/** What `Handbook` keeps for `acme`. */
export async function handbookAccount(request: APIRequestContext, email: string): Promise<Account | null> {
  const answer = await request.get(`${HANDBOOK}/accounts?tenant=${encodeURIComponent(ACME)}`, local)
  return ((await answer.json()) as Account[]).find((it) => it.userName === email) ?? null
}

export async function handbookIdOf(page: Page): Promise<string> {
  const answer = await api(page, 'GET', '/api/admin/service-providers')
  const { serviceProviders } = JSON.parse(answer.body) as { serviceProviders: { id: string; name: string }[] }
  const id = serviceProviders.find((it) => it.name === 'Handbook')?.id
  if (id === undefined) throw new Error('acme does not hold Handbook, run make up')
  return id
}

/** Connects the service of the compose network to [sp] and turns it on, through the API. */
export async function provisionedAt(page: Page, sp: string) {
  const path = `/api/admin/service-providers/${sp}/provisioning`
  expect((await api(page, 'PUT', path, { url: SERVICE, token: SERVICE_TOKEN })).status).toBe(204)
  await expect.poll(async () => (await api(page, 'POST', `${path}/activation`)).status, { timeout: 20_000 }).toBe(204)
}
