import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import { h } from 'vue'
import Field from './Field.vue'

describe('the field', () => {
  test('labels its input and passes attributes and the value through', async () => {
    const wrapper = mount(Field, { props: { label: 'Email', modelValue: 'a@b.test' }, attrs: { type: 'email', autocomplete: 'username', required: true } })
    const input = wrapper.get('input')
    expect(wrapper.get('label').text()).toBe('Email')
    expect(wrapper.get('label').attributes('for')).toBe(input.attributes('id'))
    expect(input.attributes()).toMatchObject({ type: 'email', autocomplete: 'username', required: '' })
    expect(input.element.value).toBe('a@b.test')
    expect(input.attributes('aria-invalid')).toBeUndefined()
    expect(input.attributes('aria-describedby')).toBeUndefined()
    await input.setValue('c@d.test')
    expect(wrapper.emitted('update:modelValue')).toEqual([['c@d.test']])
  })

  test('describes its input by the hint', () => {
    const wrapper = mount(Field, { props: { label: 'Email', hint: 'The one you were invited with', id: 'email' } })
    expect(wrapper.get('input').attributes('aria-describedby')).toBe('email-hint')
    expect(wrapper.get('#email-hint').text()).toBe('The one you were invited with')
  })

  test('marks its input invalid and describes it by the error after the hint', () => {
    const wrapper = mount(Field, { props: { label: 'Email', hint: 'Hint', error: 'Enter an email address', id: 'email' } })
    const input = wrapper.get('input')
    expect(input.attributes()).toMatchObject({ 'aria-invalid': 'true', 'aria-describedby': 'email-hint email-error' })
    expect(wrapper.get('#email-error').text()).toBe('Enter an email address')
    expect(wrapper.find('[style]').exists()).toBe(false)
  })

  test('is valid with an empty or null error', () => {
    for (const error of ['', null]) {
      const wrapper = mount(Field, { props: { label: 'Email', error } })
      expect(wrapper.get('input').attributes('aria-invalid')).toBeUndefined()
      expect(wrapper.find('.field__error').exists()).toBe(false)
    }
  })

  test('hands the wiring to a control of its own', () => {
    const wrapper = mount(Field, {
      props: { label: 'Role', error: 'Pick a role', id: 'role' },
      slots: { default: ({ control }: { control: object }) => h('select', control) },
    })
    expect(wrapper.find('input').exists()).toBe(false)
    expect(wrapper.get('select').attributes()).toMatchObject({ id: 'role', 'aria-invalid': 'true', 'aria-describedby': 'role-error' })
    expect(wrapper.get('label').attributes('for')).toBe('role')
  })
})
