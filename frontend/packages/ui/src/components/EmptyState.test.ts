import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import EmptyState from './EmptyState.vue'

describe('the empty state', () => {
  test('shows a title under a decorative icon', () => {
    const wrapper = mount(EmptyState, { props: { title: 'No services yet' } })
    expect(wrapper.get('.empty-state__title').text()).toBe('No services yet')
    expect(wrapper.get('svg').attributes('aria-hidden')).toBe('true')
    expect(wrapper.find('[style]').exists()).toBe(false)
  })
})
