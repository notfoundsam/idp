import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import { defineComponent, h, nextTick, ref } from 'vue'
import Button from './Button.vue'

const click = (element: Element) => element.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }))

describe('the button', () => {
  test.each(['primary', 'secondary', 'danger', 'ghost'] as const)('shows the %s variant, a plain button by default', (variant) => {
    const wrapper = mount(Button, { props: { variant }, slots: { default: 'Save' } })
    const button = wrapper.get('button')
    expect(button.text()).toBe('Save')
    expect(button.classes()).toContain(`button--${variant}`)
    expect(button.attributes('type')).toBe('button')
    expect(button.attributes('aria-busy')).toBeUndefined()
    expect(button.attributes('disabled')).toBeUndefined()
    expect(wrapper.find('[style]').exists()).toBe(false)
  })

  test('is secondary unless told otherwise, and fills the width when asked', () => {
    expect(mount(Button).get('button').classes()).toEqual(['button', 'button--secondary'])
    expect(mount(Button, { props: { block: true } }).get('button').classes()).toContain('button--block')
  })

  test('with a link is an anchor that looks like the button, which a click follows', () => {
    const wrapper = mount(Button, { props: { variant: 'primary', href: 'mailto:sales@idp.test' }, attrs: { target: '_blank' }, slots: { default: 'Contact sales' } })
    expect(wrapper.find('button').exists()).toBe(false)
    const link = wrapper.get('a')
    expect(link.text()).toBe('Contact sales')
    expect(link.classes()).toEqual(['button', 'button--primary'])
    expect(link.attributes()).toMatchObject({ href: 'mailto:sales@idp.test', target: '_blank' })
    expect(link.attributes('type')).toBeUndefined()
  })

  test('submits its form', () => {
    let submits = 0
    const wrapper = mount(() => h('form', { onSubmit: (event: Event) => (event.preventDefault(), submits++) }, [h(Button, { type: 'submit' }, () => 'Go')]), {
      attachTo: document.body,
    })
    click(wrapper.get('button').element)
    expect(submits).toBe(1)
    wrapper.unmount()
  })

  test('passes a click on', () => {
    let clicks = 0
    const wrapper = mount(Button, { attrs: { onClick: () => clicks++ } })
    click(wrapper.get('button').element)
    expect(clicks).toBe(1)
  })

  test('while loading is busy, disabled and shows a spinner hidden from assistive technology', () => {
    const wrapper = mount(Button, { props: { loading: true }, slots: { default: 'Save' } })
    const button = wrapper.get('button')
    expect(button.attributes()).toMatchObject({ 'aria-busy': 'true', disabled: '' })
    expect(button.text()).toBe('Save')
    expect(wrapper.get('svg').attributes('aria-hidden')).toBe('true')
    expect(wrapper.find('[style]').exists()).toBe(false)
  })

  test('blocks a second click once the first one made it busy', async () => {
    let submits = 0
    const Form = defineComponent(() => {
      const loading = ref(false)
      return () =>
        h('form', { onSubmit: (event: Event) => (event.preventDefault(), submits++, (loading.value = true)) }, [
          h(Button, { type: 'submit', loading: loading.value }, () => 'Save'),
        ])
    })
    const wrapper = mount(Form, { attachTo: document.body })
    const button = wrapper.get('button').element
    click(button)
    await nextTick()
    click(button)
    click(button)
    expect(submits).toBe(1)
    expect(button.getAttribute('aria-busy')).toBe('true')
    wrapper.unmount()
  })

  test('neither passes on nor submits a click while loading or disabled', () => {
    for (const props of [{ loading: true }, { disabled: true }]) {
      let clicks = 0
      let submits = 0
      const wrapper = mount(
        () => h('form', { onSubmit: (event: Event) => (event.preventDefault(), submits++) }, [h(Button, { ...props, type: 'submit', onClick: () => clicks++ })]),
        { attachTo: document.body },
      )
      click(wrapper.get('button').element)
      expect([clicks, submits]).toEqual([0, 0])
      wrapper.unmount()
    }
  })
})
