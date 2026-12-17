import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { createI18n, type Locale } from '../i18n'
import Drawer from './Drawer.vue'

const global = (language: Locale = 'en') => ({
  plugins: [createI18n({ languages: [language], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })],
})

const opened = ref(false)
const Host = defineComponent(() => () => [
  h('button', { type: 'button', id: 'outside' }, 'Outside'),
  h(
    Drawer,
    { title: 'Navigation', open: opened.value, 'onUpdate:open': (value: boolean) => (opened.value = value) },
    {
      trigger: () => h('button', { type: 'button', id: 'trigger', 'aria-label': 'Open the navigation' }, '☰'),
      default: () => h('nav', [h('a', { href: '/console/', id: 'first' }, 'Sign-in methods'), h('a', { href: '/console/sessions', id: 'last' }, 'Sessions')]),
    },
  ),
])

const drawer = () => document.querySelector<HTMLElement>('[role="dialog"]')
const close = () => drawer()?.querySelector<HTMLButtonElement>('.drawer__close') as HTMLButtonElement
const focused = (element: () => Element | null) => vi.waitFor(() => expect(document.activeElement).toBe(element()))
const tab = (shift = false) => document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', shiftKey: shift, bubbles: true, cancelable: true }))

let mounted: VueWrapper | null = null

async function open(language?: Locale) {
  mounted = mount(Host, { attachTo: document.body, global: global(language) })
  const trigger = document.getElementById('trigger') as HTMLButtonElement
  trigger.focus()
  trigger.click()
  await flushPromises()
}

afterEach(async () => {
  mounted?.unmount()
  mounted = null
  opened.value = false
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

describe('the drawer', () => {
  test('opens from its trigger as a modal dialog named by its title, hides the page behind it, and injects no style element', async () => {
    await open()
    expect(opened.value).toBe(true)
    expect(document.getElementById('outside')?.closest('[aria-hidden="true"]')).not.toBeNull()
    expect(document.getElementById(drawer()?.getAttribute('aria-labelledby') ?? '')?.textContent).toBe('Navigation')
    expect(drawer()?.hasAttribute('aria-describedby')).toBe(false)
    expect(drawer()?.querySelector('nav')).not.toBeNull()
    expect(document.querySelectorAll('style')).toHaveLength(0)
  })

  test('has a close button named in the language of the page, which gives the focus back to the trigger', async () => {
    await open('ja')
    expect(close().getAttribute('aria-label')).toBe('閉じる')
    close().click()
    await flushPromises()
    expect(drawer()).toBeNull()
    expect(opened.value).toBe(false)
    await focused(() => document.getElementById('trigger'))
  })

  test('traps the focus: Tab from the last link goes to the close button, Shift+Tab from it to the last link', async () => {
    await open()
    expect(drawer()?.contains(document.activeElement)).toBe(true)
    const last = document.getElementById('last') as HTMLElement
    last.focus()
    tab()
    expect(document.activeElement).toBe(close())
    tab(true)
    expect(document.activeElement).toBe(last)
    document.getElementById('outside')?.focus()
    expect(drawer()?.contains(document.activeElement)).toBe(true)
  })

  test('closes on Escape and when its owner closes it, for example after a navigation', async () => {
    await open()
    document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(drawer()).toBeNull()

    opened.value = true
    await flushPromises()
    expect(drawer()).not.toBeNull()
    opened.value = false
    await flushPromises()
    expect(drawer()).toBeNull()
  })
})
