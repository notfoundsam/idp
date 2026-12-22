import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import Badge from './Badge.vue'

describe('the badge', () => {
  test.each(['neutral', 'accent', 'success', 'warning', 'danger', 'hub'] as const)('shows its text in the %s variant', (variant) => {
    const wrapper = mount(Badge, { props: { variant }, slots: { default: 'Hub' } })
    expect(wrapper.get('span').classes()).toEqual(['badge', `badge--${variant}`])
    expect(wrapper.text()).toBe('Hub')
  })

  test('is neutral by default', () => {
    expect(mount(Badge).get('span').classes()).toContain('badge--neutral')
  })
})
