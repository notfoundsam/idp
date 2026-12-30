import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import { MATCH_MEDIA, type MatchMedia } from '../media'
import FilterBar from './FilterBar.vue'

const screen = (wide: boolean): MatchMedia => () => ({ matches: wide, addEventListener: () => {}, removeEventListener: () => {} })

const bar = (wide: boolean, active = 0) =>
  mount(FilterBar, {
    props: { label: 'Filters', active },
    slots: { default: '<input name="role">', actions: '<button type="submit">Show</button>' },
    global: { provide: { [MATCH_MEDIA as symbol]: screen(wide) } },
  })

describe('the filter bar', () => {
  test('is a named form in the open on a wide screen, and tells when it is sent', async () => {
    const wrapper = bar(true, 2)
    expect(wrapper.find('details').exists()).toBe(false)
    expect(wrapper.get('form').attributes('aria-label')).toBe('Filters')
    expect(wrapper.find('input[name="role"]').exists()).toBe(true)
    await wrapper.get('form').trigger('submit')
    expect(wrapper.emitted('submit')).toHaveLength(1)
  })

  test('folds behind its label on a phone, which counts the filters in use', () => {
    const idle = bar(false)
    expect(idle.get('details').attributes('open')).toBeUndefined()
    expect(idle.get('summary').text()).toBe('Filters')
    expect(bar(false, 2).get('summary').text()).toMatch(/^Filters\s*2$/)
  })
})
