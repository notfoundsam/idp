import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { adminAt, consoleAt, EMAIL, factorsWith, inBody, PHONE, sessionsOf, settle } from './testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

async function start(page: Awaited<ReturnType<typeof consoleAt>>) {
  mounted = await page.start()
  return mounted
}

async function userAt(path: string, options: Parameters<typeof consoleAt>[1] = {}) {
  const page = await consoleAt(path, options)
  page.answer('getSessions', sessionsOf())
  page.answer('getFactors', factorsWith())
  return page
}

const groups = (root: ParentNode) =>
  [...root.querySelectorAll('nav ul')].map((list) => ({
    label: document.getElementById(list.getAttribute('aria-labelledby') ?? '')?.textContent,
    links: [...list.querySelectorAll('a')].map((it) => [it.textContent?.trim(), it.getAttribute('href')]),
  }))

const current = (root: ParentNode) => [...root.querySelectorAll('a[aria-current="page"]')].map((it) => it.textContent?.trim())

const drawer = () => document.querySelector<HTMLElement>('[role="dialog"]')
const opener = () => inBody<HTMLButtonElement>('button[aria-label="Open the navigation"]')[0]

async function openDrawer() {
  opener()?.click()
  await settle()
}

describe('the shell', () => {
  test('shows a user the host, the account and their own pages only', async () => {
    const wrapper = await start(await userAt('/'))
    expect(wrapper.get('[data-testid="console-host"]').text()).toBe('acme.idp.test')
    expect(wrapper.get('header [data-testid="account-email"]').text()).toBe(EMAIL)
    expect(wrapper.get('header [role="img"]').attributes('aria-label')).toBe('Identity provider')
    expect(wrapper.get('nav').attributes('aria-label')).toBe('Navigation')
    expect(groups(wrapper.element)).toEqual([
      {
        label: 'My account',
        links: [
          ['Sign-in methods', '/console/security'],
          ['Sessions', '/console/sessions'],
        ],
      },
    ])
    expect(wrapper.find('[data-testid="admin-nav"]').exists()).toBe(false)
    expect(current(wrapper.element)).toEqual(['Sign-in methods'])
    expect(opener()).toBeUndefined()
  })

  test('shows an admin the administration first, then their own pages', async () => {
    const wrapper = await start(await adminAt('/sessions'))
    expect(groups(wrapper.element)).toEqual([
      {
        label: 'Administration',
        links: [
          ['Overview', '/console/'],
          ['Users', '/console/admin/users'],
          ['Groups', '/console/admin/groups'],
          ['Directory sync', '/console/admin/directory'],
          ['Services', '/console/admin/service-providers'],
          ['Sign-in policy', '/console/admin/policy'],
          ['Audit log', '/console/admin/audit'],
          ['Plan', '/console/admin/plan'],
        ],
      },
      {
        label: 'My account',
        links: [
          ['Sign-in methods', '/console/security'],
          ['Sessions', '/console/sessions'],
        ],
      },
    ])
    expect(current(wrapper.element)).toEqual(['Sessions'])
  })

  test('marks the page that a navigation leads to, and keeps the item of a list marked on the pages it opens', async () => {
    const page = await adminAt('/')
    page.answer('getUser', {
      id: '5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47',
      email: 'carol@acme.test',
      name: null,
      role: 'USER',
      status: 'ACTIVE',
      serviceProviders: [],
      groups: [],
      directory: null,
      events: [],
    })
    const wrapper = await start(page)
    await wrapper.findAll('nav a').find((it) => it.text() === 'Users')?.trigger('click')
    await settle()
    expect(page.router.currentRoute.value.name).toBe('users')
    expect(current(wrapper.element)).toEqual(['Users'])

    await page.router.push('/admin/users/5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47')
    await settle()
    expect(current(wrapper.element)).toEqual(['Users'])
  })

  test('keeps the services marked on their signing keys', async () => {
    const page = await adminAt('/admin/signing-keys')
    page.answer('listSigningKeys', [])
    expect(current((await start(page)).element)).toEqual(['Services'])
  })

  test('without the account shows no email but still the account menu', async () => {
    const page = await consoleAt('/')
    page.answer('getSessions', new TypeError('Failed to fetch'))
    page.answer('getFactors', factorsWith())
    const wrapper = await start(page)
    expect(wrapper.find('[data-testid="account-email"]').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="Account menu"]').exists()).toBe(true)
  })
})

describe('the drawer of a phone', () => {
  test('replaces the sidebar, opens from ☰ with the navigation, and closes from its button', async () => {
    const wrapper = await start(await userAt('/', { width: PHONE }))
    expect(wrapper.find('aside').exists()).toBe(false)
    expect(wrapper.find('nav').exists()).toBe(false)
    expect(wrapper.get('[data-testid="account-email"]').text()).toBe(EMAIL)
    expect(drawer()).toBeNull()

    await openDrawer()
    expect(drawer()?.getAttribute('aria-labelledby')).not.toBeNull()
    expect(document.getElementById(drawer()?.getAttribute('aria-labelledby') ?? '')?.textContent).toBe('Navigation')
    expect(groups(drawer() as HTMLElement).map((it) => it.label)).toEqual(['My account'])
    expect(current(drawer() as HTMLElement)).toEqual(['Sign-in methods'])
    expect(document.querySelectorAll('style')).toHaveLength(0)

    drawer()?.querySelector<HTMLButtonElement>('button[aria-label="Close"]')?.click()
    await settle()
    expect(drawer()).toBeNull()
  })

  test('closes when a link takes the user to another page', async () => {
    const page = await adminAt('/')
    const wrapper = await start(page)
    page.resize(PHONE)
    await settle()
    await openDrawer()
    expect(groups(drawer() as HTMLElement).map((it) => it.label)).toEqual(['Administration', 'My account'])

    const users = [...(drawer()?.querySelectorAll('a') ?? [])].find((it) => it.textContent?.trim() === 'Users')
    users?.click()
    await settle()
    expect(page.router.currentRoute.value.name).toBe('users')
    await vi.waitFor(() => expect(drawer()).toBeNull())
    expect(wrapper.find('[data-testid="admin-nav"]').exists()).toBe(false)
  })

  test('closes and gives way to the sidebar when the screen grows', async () => {
    const page = await userAt('/', { width: PHONE })
    const wrapper = await start(page)
    await openDrawer()
    expect(drawer()).not.toBeNull()

    page.resize(1280)
    await settle()
    expect(drawer()).toBeNull()
    expect(wrapper.find('aside nav').exists()).toBe(true)
    expect(opener()).toBeUndefined()
  })

  test('closes also when the user picks the page already shown', async () => {
    const page = await userAt('/sessions', { width: PHONE })
    await start(page)
    await openDrawer()
    const sessions = [...(drawer()?.querySelectorAll('a') ?? [])].find((it) => it.textContent?.trim() === 'Sessions')
    sessions?.click()
    await settle()
    expect(page.router.currentRoute.value.name).toBe('sessions')
    await vi.waitFor(() => expect(drawer()).toBeNull())
  })
})
