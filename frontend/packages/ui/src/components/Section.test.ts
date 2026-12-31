import { mount } from '@vue/test-utils'
import { describe, expect, test, vi } from 'vitest'
import { defineComponent, h, inject } from 'vue'
import { LANDING, SECTION_ANCHOR } from '../landing'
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

  test('tells what stands in it its anchor, and scrolls into view when the address leads to it', () => {
    const Inside = defineComponent(() => {
      const anchor = inject(SECTION_ANCHOR, 'none')
      return () => h('p', anchor)
    })
    const scrolled = vi.spyOn(HTMLElement.prototype, 'scrollIntoView')
    const section = (anchor?: string) =>
      mount(Section, { props: { anchor }, slots: { default: () => h(Inside) }, global: { provide: { [LANDING as symbol]: (it: string) => it === 'passkeys' } } })
    expect(section().get('p').text()).toBe('none')
    expect(section('password').get('section').attributes('id')).toBe('password')
    expect(scrolled).not.toHaveBeenCalled()
    const wrapper = section('passkeys')
    expect(wrapper.get('p').text()).toBe('passkeys')
    expect(scrolled.mock.contexts).toEqual([wrapper.get('section').element])
    scrolled.mockRestore()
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
