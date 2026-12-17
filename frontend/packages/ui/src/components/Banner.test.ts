import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import Banner from './Banner.vue'

describe('the banner', () => {
  test.each([
    ['info', 'status'],
    ['success', 'status'],
    ['warning', 'status'],
    ['hub', 'status'],
    ['danger', 'alert'],
  ] as const)('of %s is announced as %s, with a decorative icon', (variant, role) => {
    const wrapper = mount(Banner, { props: { variant }, slots: { default: 'Text' } })
    const banner = wrapper.get(`[role="${role}"]`)
    expect(banner.classes()).toContain(`banner--${variant}`)
    expect(banner.text()).toBe('Text')
    expect(wrapper.get('svg').attributes('aria-hidden')).toBe('true')
    expect(wrapper.find('[style]').exists()).toBe(false)
  })

  test('is info by default, with a title and actions only when given', () => {
    const plain = mount(Banner, { slots: { default: 'Text' } })
    expect(plain.get('[role="status"]').classes()).toContain('banner--info')
    expect(plain.find('.banner__title').exists()).toBe(false)
    expect(plain.find('.banner__actions').exists()).toBe(false)
    const full = mount(Banner, { props: { title: 'Heads up' }, slots: { default: 'Text', actions: '<button>Act</button>' } })
    expect(full.get('.banner__title').text()).toBe('Heads up')
    expect(full.get('.banner__actions button').text()).toBe('Act')
  })
})
