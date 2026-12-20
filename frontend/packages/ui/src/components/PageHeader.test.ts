import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import PageHeader from './PageHeader.vue'

describe('the page header', () => {
  test('names the page in its one h1, with a description and actions', () => {
    const wrapper = mount(PageHeader, {
      props: { title: 'Users', description: 'Find a user by email' },
      slots: { actions: '<button>Invite</button>', meta: '<span>2 of 5</span>' },
    })
    expect(wrapper.findAll('h1').map((it) => it.text())).toEqual(['Users'])
    expect(wrapper.get('.page-header__description').text()).toBe('Find a user by email')
    expect(wrapper.get('.page-header__actions button').text()).toBe('Invite')
    expect(wrapper.text()).toContain('2 of 5')
  })

  test('leaves out what it is not given', () => {
    const wrapper = mount(PageHeader, { props: { title: 'Users' } })
    expect(wrapper.find('.page-header__description').exists()).toBe(false)
    expect(wrapper.find('.page-header__actions').exists()).toBe(false)
  })

  test('gives its heading the focus on request, which Tab never reaches', () => {
    const wrapper = mount(PageHeader, { props: { title: 'Users' }, attachTo: document.body })
    expect(wrapper.get('h1').attributes('tabindex')).toBe('-1')
    wrapper.vm.focus()
    expect(document.activeElement).toBe(wrapper.get('h1').element)
    wrapper.unmount()
  })
})
