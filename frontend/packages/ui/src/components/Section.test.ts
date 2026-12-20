import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import Section from './Section.vue'

describe('the section', () => {
  test('is a region named by its heading, with a description, actions and content', () => {
    const wrapper = mount(Section, {
      props: { title: 'Passkeys', description: 'Sign in without a password' },
      slots: { default: '<p>content</p>', actions: '<button>Add</button>' },
    })
    const heading = wrapper.get('h2')
    expect(heading.text()).toBe('Passkeys')
    expect(wrapper.get('section').attributes('aria-labelledby')).toBe(heading.attributes('id'))
    expect(wrapper.get('.section__description').text()).toBe('Sign in without a password')
    expect(wrapper.get('.section__actions button').text()).toBe('Add')
    expect(wrapper.get('.section__body').text()).toBe('content')
  })

  test('without a title has no header and no name', () => {
    const wrapper = mount(Section, { slots: { default: 'content' } })
    expect(wrapper.find('header').exists()).toBe(false)
    expect(wrapper.get('section').attributes('aria-labelledby')).toBeUndefined()
  })

  test('is marked as a danger zone only when asked', () => {
    expect(mount(Section, { props: { title: 'Danger zone', danger: true } }).get('section').classes()).toContain('section--danger')
    expect(mount(Section, { props: { title: 'Passkeys' } }).get('section').classes()).not.toContain('section--danger')
  })
})
