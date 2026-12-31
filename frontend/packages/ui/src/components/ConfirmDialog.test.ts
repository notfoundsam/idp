import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test, vi } from 'vitest'
import { defineComponent, h, nextTick, ref } from 'vue'
import { createI18n } from '../i18n'
import ConfirmDialog from './ConfirmDialog.vue'

const global = { plugins: [createI18n({ languages: ['en'], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })] }

const deferred = () => {
  let resolve: () => void = () => {}
  let reject: (error: unknown) => void = () => {}
  const promise = new Promise<void>((yes, no) => ((resolve = yes), (reject = no)))
  return { promise, resolve, reject }
}

function mountDialog(action: () => Promise<unknown>, options: { danger?: boolean; errorSlot?: boolean } = {}) {
  const calls = { count: 0 }
  const Host = defineComponent(() => () =>
    h(
      ConfirmDialog,
      {
        title: 'Erase the user?',
        confirmLabel: 'Erase',
        danger: options.danger,
        action: () => (calls.count++, action()),
      },
      {
        trigger: () => h('button', { type: 'button', id: 'trigger' }, 'Erase…'),
        default: () => h('p', 'Their sign-in methods and sessions go for good.'),
        ...(options.errorSlot ? { error: ({ error }: { error: unknown }) => h('p', { role: 'alert' }, `Failed: ${String(error)}`) } : {}),
      },
    ),
  )
  const wrapper = mount(Host, { attachTo: document.body, global })
  return { wrapper, calls }
}

const dialog = () => document.querySelector<HTMLElement>('[role="alertdialog"]')
const button = (name: string) => [...document.querySelectorAll('button')].find((it) => it.textContent?.trim() === name) as HTMLButtonElement
const escape = () => document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))

async function open() {
  const trigger = document.getElementById('trigger') as HTMLButtonElement
  trigger.focus()
  trigger.click()
  await flushPromises()
}

/** Reka moves the focus back in a task after the dialog closes, as in a browser. */
const focused = (element: () => Element | null) => vi.waitFor(() => expect(document.activeElement).toBe(element()))

afterEach(async () => {
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

describe('the confirm dialog', () => {
  test('opens from its trigger with the title, the consequence, cancel and confirm, and injects no style element', async () => {
    const { wrapper } = mountDialog(() => Promise.resolve())
    expect(dialog()).toBeNull()
    await open()
    const shown = dialog()
    expect(shown).not.toBeNull()
    const title = document.getElementById(shown?.getAttribute('aria-labelledby') ?? '')
    expect(title?.textContent).toBe('Erase the user?')
    expect(document.getElementById(shown?.getAttribute('aria-describedby') ?? '')?.textContent).toBe('Their sign-in methods and sessions go for good.')
    expect(button('Cancel')).toBeDefined()
    expect(button('Erase').classList).toContain('button--primary')
    expect(document.activeElement).toBe(button('Cancel'))
    expect(document.querySelectorAll('style')).toHaveLength(0)
    expect(document.querySelector('[role="alertdialog"] [style]')).toBeNull()
    wrapper.unmount()
  })

  test('in the danger variant confirms with a danger button under a warning icon', async () => {
    const { wrapper } = mountDialog(() => Promise.resolve(), { danger: true })
    await open()
    expect(button('Erase').classList).toContain('button--danger')
    expect(dialog()?.classList).toContain('confirm--danger')
    expect(dialog()?.querySelector('svg')?.getAttribute('aria-hidden')).toBe('true')
    wrapper.unmount()
  })

  test('runs the action once, stays busy until it ends, then closes and gives the focus back to the trigger', async () => {
    const running = deferred()
    const { wrapper, calls } = mountDialog(() => running.promise)
    await open()
    button('Erase').click()
    await nextTick()
    expect(calls.count).toBe(1)
    expect(dialog()?.getAttribute('aria-busy')).toBe('true')
    expect(button('Erase').getAttribute('aria-busy')).toBe('true')
    expect(button('Erase').disabled).toBe(true)
    expect(button('Cancel').disabled).toBe(true)
    button('Erase').click()
    expect(calls.count).toBe(1)

    escape()
    await flushPromises()
    expect(dialog()).not.toBeNull()

    running.resolve()
    await flushPromises()
    expect(dialog()).toBeNull()
    await focused(() => document.getElementById('trigger'))
    wrapper.unmount()
  })

  test('shows a failed action inside the dialog, stays open and lets the user try again', async () => {
    let attempt = 0
    const { wrapper, calls } = mountDialog(() => (attempt++ === 0 ? Promise.reject(new Error('refused')) : Promise.resolve()), { errorSlot: true })
    await open()
    button('Erase').click()
    await flushPromises()
    expect(dialog()).not.toBeNull()
    expect(dialog()?.querySelector('[role="alert"]')?.textContent).toBe('Failed: Error: refused')
    expect(dialog()?.querySelector('[role="alert"]')?.parentElement, 'the dialog frames no message that has a frame').toBe(dialog())
    expect(dialog()?.getAttribute('aria-busy')).toBeNull()
    expect(button('Erase').disabled).toBe(false)

    button('Erase').click()
    await flushPromises()
    expect(calls.count).toBe(2)
    expect(dialog()).toBeNull()
    wrapper.unmount()
  })

  test('without an error slot names the failure in general terms, and forgets it when opened again', async () => {
    const { wrapper } = mountDialog(() => Promise.reject(new Error('refused')))
    await open()
    button('Erase').click()
    await flushPromises()
    expect(dialog()?.querySelector('[role="alert"]')?.textContent).toBe('Something went wrong. Try again.')
    expect(dialog()?.querySelectorAll('.banner')).toHaveLength(1)

    button('Cancel').click()
    await flushPromises()
    expect(dialog()).toBeNull()
    await open()
    expect(dialog()?.querySelector('[role="alert"]')).toBeNull()
    wrapper.unmount()
  })

  test('cancels on Escape and on Cancel without running the action, and gives the focus back to the trigger', async () => {
    const { wrapper, calls } = mountDialog(() => Promise.resolve())
    await open()
    escape()
    await flushPromises()
    expect(dialog()).toBeNull()
    await focused(() => document.getElementById('trigger'))

    await open()
    button('Cancel').click()
    await flushPromises()
    expect(dialog()).toBeNull()
    await focused(() => document.getElementById('trigger'))
    expect(calls.count).toBe(0)
    wrapper.unmount()
  })

  test('opens and closes through v-model without a trigger', async () => {
    const opened = ref(false)
    const wrapper = mount(
      defineComponent(() => () =>
        h(
          ConfirmDialog,
          {
            title: 'Remove the service?',
            confirmLabel: 'Remove',
            action: () => Promise.resolve(),
            open: opened.value,
            'onUpdate:open': (value: boolean) => (opened.value = value),
          },
          () => 'Its users can no longer sign in to it.',
        ),
      ),
      { attachTo: document.body, global },
    )
    opened.value = true
    await flushPromises()
    expect(dialog()).not.toBeNull()
    button('Remove').click()
    await flushPromises()
    expect(opened.value).toBe(false)
    expect(dialog()).toBeNull()
    wrapper.unmount()
  })
})
