import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { createI18n, LOCALE_KEY, type Locale } from '../i18n'
import type { MenuItem } from './Menu.vue'
import UserMenu from './UserMenu.vue'

const stored = new Map<string, string>()

function i18n(language: Locale = 'en') {
  return createI18n(
    { languages: [language], storage: () => ({ getItem: (key) => stored.get(key) ?? null, setItem: (key, value) => void stored.set(key, value) }) },
    { strict: true },
  )
}

const selected: string[] = []
const items: MenuItem[] = [{ label: 'Sign out', select: () => selected.push('sign out') }]

const trigger = () => document.querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]') as HTMLButtonElement
const menu = () => document.querySelector<HTMLElement>('[role="menu"]')
const radios = () => [...document.querySelectorAll<HTMLElement>('[role="menuitemradio"]')]
const item = (name: string) => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((it) => it.textContent?.trim() === name)
const press = (key: string, target: Element | null | undefined = document.activeElement) =>
  target?.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }))
const focused = (element: () => Element | null) => vi.waitFor(() => expect(document.activeElement).toBe(element()))

function mountMenu(options: { language?: Locale; items?: MenuItem[]; account?: string } = {}) {
  const plugin = i18n(options.language)
  const wrapper = mount(UserMenu, { props: { label: 'Account menu', items: options.items ?? items, account: options.account }, attachTo: document.body, global: { plugins: [plugin] } })
  return { wrapper, plugin }
}

async function open() {
  trigger().focus()
  press('Enter')
  await flushPromises()
}

afterEach(async () => {
  await new Promise((resolve) => setTimeout(resolve))
  selected.length = 0
  stored.clear()
  document.body.replaceChildren()
  document.documentElement.lang = 'en'
})

describe('the user menu', () => {
  test('is a button named by its label that shows only an icon, closed at first', () => {
    const { wrapper } = mountMenu()
    expect(trigger().getAttribute('aria-label')).toBe('Account menu')
    expect(trigger().querySelector('svg')?.getAttribute('aria-hidden')).toBe('true')
    expect(menu()).toBeNull()
    wrapper.unmount()
  })

  test('says above the language who is signed in, and nothing without an account', async () => {
    const named = mountMenu({ account: 'alice@acme.test' })
    await open()
    expect(menu()?.firstElementChild?.textContent).toBe('alice@acme.test')
    named.wrapper.unmount()

    const { wrapper } = mountMenu()
    await open()
    expect(menu()?.querySelector('.user-menu__account')).toBeNull()
    wrapper.unmount()
  })

  test('offers each language named in itself with the current one checked, then the items, and injects no style element', async () => {
    const { wrapper } = mountMenu({ language: 'ja' })
    await open()
    const group = document.querySelector('[role="group"]')
    expect(document.getElementById(group?.getAttribute('aria-labelledby') ?? '')?.textContent).toBe('言語')
    expect(radios().map((it) => [it.textContent?.trim(), it.getAttribute('lang'), it.getAttribute('aria-checked')])).toEqual([
      ['English', 'en', 'false'],
      ['Русский', 'ru', 'false'],
      ['日本語', 'ja', 'true'],
    ])
    expect(item('Sign out')).toBeDefined()
    expect(document.querySelectorAll('style')).toHaveLength(0)
    wrapper.unmount()
  })

  test('picking a language shows the pages in it and keeps the pick', async () => {
    const { wrapper, plugin } = mountMenu()
    await open()
    radios()[1]?.click()
    await flushPromises()
    expect(plugin.locale.value).toBe('ru')
    expect(document.documentElement.lang).toBe('ru')
    expect(stored.get(LOCALE_KEY)).toBe('ru')
    expect(selected).toEqual([])
    wrapper.unmount()
  })

  test('runs an item once the menu has closed, with the focus back on its button', async () => {
    const { wrapper } = mountMenu()
    await open()
    item('Sign out')?.focus()
    press('Enter', item('Sign out'))
    await flushPromises()
    expect(selected).toEqual(['sign out'])
    expect(menu()).toBeNull()
    await focused(trigger)
    expect(stored.size).toBe(0)
    wrapper.unmount()
  })

  test('closes on Escape without running anything, and a disabled item does not run', async () => {
    const { wrapper } = mountMenu({ items: [{ label: 'Sign out', select: () => selected.push('sign out'), disabled: true }] })
    await open()
    expect(item('Sign out')?.getAttribute('aria-disabled')).toBe('true')
    item('Sign out')?.click()
    await flushPromises()
    expect(selected).toEqual([])
    press('Escape')
    await flushPromises()
    expect(menu()).toBeNull()
    await focused(trigger)
    wrapper.unmount()
  })
})
