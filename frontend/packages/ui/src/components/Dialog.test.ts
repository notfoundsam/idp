import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { defineComponent, h } from 'vue'
import { createI18n } from '../i18n'
import Dialog from './Dialog.vue'

const global = { plugins: [createI18n({ languages: ['en'], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })] }

const dialog = () => document.querySelector<HTMLElement>('[role="dialog"]')
const focused = (element: () => Element | null) => vi.waitFor(() => expect(document.activeElement).toBe(element()))

function mountDialog(description?: string, persistent?: boolean) {
  const Host = defineComponent(() => () =>
    h(
      Dialog,
      { title: 'Signing certificate', description, persistent },
      {
        trigger: () => h('button', { type: 'button', id: 'trigger' }, 'Show'),
        default: () => h('pre', 'MIIB…'),
        actions: () => h('button', { type: 'button', id: 'copy' }, 'Copy'),
      },
    ),
  )
  return mount(Host, { attachTo: document.body, global })
}

async function open() {
  const trigger = document.getElementById('trigger') as HTMLButtonElement
  trigger.focus()
  trigger.click()
  await flushPromises()
}

afterEach(async () => {
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

describe('the dialog', () => {
  test('opens with its title, description, body and actions, and injects no style element', async () => {
    const warn = vi.spyOn(console, 'warn')
    const wrapper = mountDialog('Give it to the service.')
    await open()
    const shown = dialog()
    expect(document.querySelector('[data-v-app]')?.getAttribute('aria-hidden')).toBe('true')
    expect(document.getElementById(shown?.getAttribute('aria-labelledby') ?? '')?.textContent).toBe('Signing certificate')
    expect(document.getElementById(shown?.getAttribute('aria-describedby') ?? '')?.textContent).toBe('Give it to the service.')
    expect(shown?.querySelector('pre')?.textContent).toBe('MIIB…')
    expect(shown?.querySelector('#copy')).not.toBeNull()
    expect(document.querySelectorAll('style')).toHaveLength(0)
    expect(warn).not.toHaveBeenCalled()
    warn.mockRestore()
    wrapper.unmount()
  })

  test('without a description points at none and does not warn', async () => {
    const warn = vi.spyOn(console, 'warn')
    const wrapper = mountDialog()
    await open()
    expect(dialog()?.hasAttribute('aria-describedby')).toBe(false)
    expect(warn).not.toHaveBeenCalled()
    warn.mockRestore()
    wrapper.unmount()
  })

  test('closes with its close button and on Escape, and gives the focus back to the trigger', async () => {
    const wrapper = mountDialog()
    await open()
    const close = dialog()?.querySelector<HTMLButtonElement>('[aria-label="Close"]')
    close?.click()
    await flushPromises()
    expect(dialog()).toBeNull()
    await focused(() => document.getElementById('trigger'))

    await open()
    document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(dialog()).toBeNull()
    await focused(() => document.getElementById('trigger'))
    wrapper.unmount()
  })

  test.each([
    [undefined, false],
    [true, true],
  ])('persistent: %s, a press beside it and Escape leave it open: %s', async (persistent, stays) => {
    const wrapper = mountDialog(undefined, persistent)
    const outside = [
      () => document.querySelector('.overlay')?.dispatchEvent(new Event('pointerdown', { bubbles: true })),
      () => document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })),
    ]
    for (const press of outside) {
      if (dialog() === null) await open()
      await new Promise((resolve) => setTimeout(resolve))
      expect(dialog()?.querySelector('[aria-label="Close"]') === null).toBe(stays)
      press()
      await flushPromises()
      expect(dialog() !== null).toBe(stays)
    }
    wrapper.unmount()
  })
})
