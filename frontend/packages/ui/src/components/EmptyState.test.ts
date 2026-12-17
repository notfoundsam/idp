import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import EmptyState from './EmptyState.vue'

describe('the empty state', () => {
  test('shows a title, a description and actions under a decorative icon', () => {
    const wrapper = mount(EmptyState, {
      props: { title: 'No services yet', description: 'Add the first one' },
      slots: { actions: '<button>Add a service</button>' },
    })
    expect(wrapper.get('.empty-state__title').text()).toBe('No services yet')
    expect(wrapper.get('.empty-state__description').text()).toBe('Add the first one')
    expect(wrapper.get('button').text()).toBe('Add a service')
    expect(wrapper.get('svg').attributes('aria-hidden')).toBe('true')
    expect(wrapper.find('[style]').exists()).toBe(false)
  })

  test('leaves out what it is not given', () => {
    const wrapper = mount(EmptyState, { props: { title: 'Nothing here' } })
    expect(wrapper.find('.empty-state__description').exists()).toBe(false)
    expect(wrapper.find('.empty-state__actions').exists()).toBe(false)
  })
})
