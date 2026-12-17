import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { createI18n } from '../i18n'
import ConfirmDialog from './ConfirmDialog.vue'
import Menu, { type MenuItem } from './Menu.vue'

const global = { plugins: [createI18n({ languages: ['en'], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })] }

const selected: string[] = []
const items: MenuItem[] = [
  { label: 'Configure', select: () => selected.push('configure') },
  { label: 'Download metadata', select: () => selected.push('download'), disabled: true },
  { label: 'Remove', select: () => selected.push('remove'), danger: true },
]

const trigger = () => document.querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]') as HTMLButtonElement
const menu = () => document.querySelector<HTMLElement>('[role="menu"]')
const menuItems = () => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')]
const press = (key: string, target: Element | null = document.activeElement) =>
  target?.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }))

/** Reka moves the focus back in a task after the menu closes, as in a browser. */
const focused = (element: () => Element | null) => vi.waitFor(() => expect(document.activeElement).toBe(element()))
const settled = () => new Promise((resolve) => setTimeout(resolve))

async function openWith(key: string) {
  trigger().focus()
  press(key)
  await flushPromises()
}

afterEach(async () => {
  await settled()
  selected.length = 0
  document.body.replaceChildren()
})

describe('the menu', () => {
  test('is a button named by its label that shows only an icon', () => {
    const wrapper = mount(Menu, { props: { label: 'Actions for sp.example.com', items }, attachTo: document.body, global })
    expect(trigger().getAttribute('aria-label')).toBe('Actions for sp.example.com')
    expect(trigger().getAttribute('aria-expanded')).toBe('false')
    expect(trigger().querySelector('svg')?.getAttribute('aria-hidden')).toBe('true')
    expect(menu()).toBeNull()
    wrapper.unmount()
  })

  test('opens from the keyboard on the first item, injects no style element, and marks the disabled and the danger item', async () => {
    const wrapper = mount(Menu, { props: { label: 'Actions', items }, attachTo: document.body, global })
    await openWith('Enter')
    expect(menu()).not.toBeNull()
    expect(trigger().getAttribute('aria-expanded')).toBe('true')
    expect(menuItems().map((it) => it.textContent?.trim())).toEqual(['Configure', 'Download metadata', 'Remove'])
    expect(document.activeElement).toBe(menuItems()[0])
    expect(menuItems()[1]?.getAttribute('aria-disabled')).toBe('true')
    expect(menuItems()[2]?.classList).toContain('menu__item--danger')
    expect(document.querySelectorAll('style')).toHaveLength(0)
    wrapper.unmount()
  })

  test('moves past the disabled item with the arrows, wraps around, and selects with Enter', async () => {
    const wrapper = mount(Menu, { props: { label: 'Actions', items }, attachTo: document.body, global })
    await openWith('ArrowDown')
    press('ArrowDown')
    expect(document.activeElement).toBe(menuItems()[2])
    press('ArrowDown')
    expect(document.activeElement).toBe(menuItems()[0])
    press('ArrowUp')
    expect(document.activeElement).toBe(menuItems()[2])
    press('Enter')
    await flushPromises()
    expect(selected).toEqual(['remove'])
    expect(menu()).toBeNull()
    await focused(trigger)
    wrapper.unmount()
  })

  test('closes on Escape without selecting and gives the focus back to its button', async () => {
    const wrapper = mount(Menu, { props: { label: 'Actions', items }, attachTo: document.body, global })
    await openWith(' ')
    expect(menu()).not.toBeNull()
    press('Escape')
    await flushPromises()
    expect(menu()).toBeNull()
    expect(selected).toEqual([])
    await focused(trigger)
    wrapper.unmount()
  })

  test('a disabled item does not select', async () => {
    const wrapper = mount(Menu, { props: { label: 'Actions', items }, attachTo: document.body, global })
    await openWith('Enter')
    menuItems()[1]?.click()
    await flushPromises()
    expect(selected).toEqual([])
    wrapper.unmount()
  })

  test('an item opens a confirm dialog, which takes the focus and gives it back to the menu button', async () => {
    const asking = ref(false)
    const Host = defineComponent(() => () => [
      h(Menu, { label: 'Actions', items: [{ label: 'Remove', danger: true, select: () => (asking.value = true) }] }),
      h(
        ConfirmDialog,
        {
          title: 'Remove the service?',
          confirmLabel: 'Remove',
          action: () => Promise.resolve(),
          open: asking.value,
          'onUpdate:open': (value: boolean) => (asking.value = value),
        },
        () => 'Its users can no longer sign in to it.',
      ),
    ])
    const wrapper = mount(Host, { attachTo: document.body, global })
    await openWith('Enter')
    press('Enter')
    await flushPromises()
    const dialog = document.querySelector('[role="alertdialog"]')
    expect(dialog).not.toBeNull()
    expect(dialog?.contains(document.activeElement)).toBe(true)
    press('Escape')
    await flushPromises()
    expect(document.querySelector('[role="alertdialog"]')).toBeNull()
    await focused(trigger)
    wrapper.unmount()
  })
})
