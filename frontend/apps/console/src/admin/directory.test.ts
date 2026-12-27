import type { Directory, DirectoryToken, Entitlements } from '@idp/api-client'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { adminAt, bodyGet, chooseFrom, click, clickInBody, en, FREE, hasButton, HUB, refused, settle, textsIn } from '../testing'

let mounted: VueWrapper | null = null

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

const TOKEN = '3f1c9a52-6b0d-4e8a-9c47-1d2e5f8a7b36'

const tokenWith = (overrides: Partial<DirectoryToken> = {}): DirectoryToken => ({
  id: TOKEN,
  name: 'Entra ID',
  createdAt: '2026-12-01T00:00:00Z',
  expiresAt: '2999-01-01T00:00:00Z',
  lastUsedAt: null,
  ...overrides,
})

const directoryWith = (overrides: Partial<Directory> = {}): Directory => ({ tokens: [], users: 0, groups: 0, ...overrides })

async function open(directories: unknown[], entitlements: Entitlements = HUB) {
  const page = await adminAt('/admin/directory', entitlements)
  page.answer('getDirectory', ...directories)
  mounted = await page.start()
  return { page, wrapper: mounted }
}

const notice = (wrapper: VueWrapper) => wrapper.get('[data-testid="admin-notice"]').text()
const has = (wrapper: VueWrapper, id: string) => wrapper.find(`[data-testid="${id}"]`).exists()

describe('the directory of an organisation', () => {
  test('without one shows where to connect it, and nothing to disconnect', async () => {
    const { wrapper } = await open([directoryWith()])
    expect(wrapper.get('[data-testid="scim-address"]').text()).toBe('https://acme.idp.test/api/scim/v2')
    expect(wrapper.get('[data-testid="no-directory-tokens"]').text()).toBe(en('directory.noTokens'))
    expect(hasButton(wrapper, en('directory.disconnect'))).toBe(false)
  })

  test('creates a token and shows its value until the admin has it', async () => {
    const { page, wrapper } = await open([directoryWith(), directoryWith({ tokens: [tokenWith()] })])
    page.answer('createDirectoryToken', refused(422), { id: TOKEN, token: 'secret-value', expiresAt: '2999-01-01T00:00:00Z' })
    await click(wrapper, en('directory.create'))
    await bodyGet('#token-name').setValue('Entra ID')
    await bodyGet('#token-days').setValue('90')

    const send = async () => {
      await bodyGet('[data-testid="token-form"]').trigger('submit')
      await settle()
    }
    await send()
    expect(bodyGet('[role="dialog"] [role="alert"]').text()).toBe(en('refused.directoryToken'))
    await send()

    expect(page.called('createDirectoryToken')[1]?.args).toEqual([{ name: 'Entra ID', days: 90 }])
    expect(wrapper.get('[data-testid="new-token"]').text()).toBe('secret-value')
    expect(wrapper.findAll('[data-testid="directory-token"]')).toHaveLength(1)
    await click(wrapper, en('directory.saved'))
    expect(wrapper.html()).not.toContain('secret-value')
  })

  test('lists when each token was used and ends, and revokes one after a confirmation', async () => {
    const tokens = [tokenWith({ lastUsedAt: '2026-12-20T10:00:00Z' }), tokenWith({ id: 't2', name: 'Old', expiresAt: '2020-01-01T00:00:00Z' })]
    const { page, wrapper } = await open([directoryWith({ tokens, users: 1200, groups: 3 }), directoryWith()])
    page.answer('revokeDirectoryToken', undefined)
    const rows = wrapper.findAll('[data-testid="directory-token"]').map((it) => it.text())
    expect(rows[0]).not.toContain(en('directory.neverUsed'))
    expect(rows[1]).toContain(en('directory.neverUsed'))
    expect(rows[1]).toContain(en('directory.ended'))
    expect(wrapper.get('[data-testid="managed-counts"]').text()).toBe('Users: 1,200, groups: 3')

    await chooseFrom('Actions for Entra ID', en('directory.revoke'))
    await clickInBody(en('directory.revokeConfirm'))
    expect(page.called('revokeDirectoryToken')[0]?.args).toEqual([TOKEN])
    expect(notice(wrapper)).toBe(en('notice.tokenRevoked', { name: 'Entra ID' }))
  })

  test('disconnects after a confirmation', async () => {
    const { page, wrapper } = await open([directoryWith({ users: 5 }), directoryWith()])
    page.answer('disconnectDirectory', undefined)
    await click(wrapper, en('directory.disconnect'))
    expect(page.called('disconnectDirectory')).toHaveLength(0)
    await clickInBody(en('directory.disconnectConfirm'))
    expect(page.called('disconnectDirectory')).toHaveLength(1)
    expect(notice(wrapper)).toBe(en('notice.directoryDisconnected'))
    expect(hasButton(wrapper, en('directory.disconnect'))).toBe(false)
  })

  test('on FREE explains the token instead of creating one, and still revokes and disconnects', async () => {
    const { wrapper } = await open([directoryWith({ tokens: [tokenWith()] })], FREE)
    expect(wrapper.get('[data-testid="hub-action"]').text()).toBe(`${en('directory.create')} Hub`)
    expect(has(wrapper, 'directory-token')).toBe(true)
    expect(hasButton(wrapper, en('directory.disconnect'))).toBe(true)
  })
})

test.each(['ru', 'ja'] as const)('the directory speaks %s', (locale) => {
  const texts = textsIn(locale)
  for (const key of ['nav.directory', 'directory.create', 'user.managed', 'hub.feature.DIRECTORY_IMPORT'] as const) expect(texts(key)).not.toBe(en(key))
})
