import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import { createI18n, type Locale } from '../i18n'
import Meter from './Meter.vue'

const global = (language: Locale = 'en') => ({
  plugins: [createI18n({ languages: [language], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })],
})

const meter = (used: number, limit: number | null, language?: Locale) =>
  mount(Meter, { props: { label: 'Users', used, limit }, global: global(language) })

describe('the meter', () => {
  test.each([
    [89, 'normal'],
    [90, 'warning'],
    [99, 'warning'],
    [100, 'danger'],
  ] as const)('at %i of 100 is %s and shows the count as text', (used, state) => {
    const wrapper = meter(used, 100)
    const bar = wrapper.get('meter')
    expect(wrapper.get('.meter').attributes('data-state')).toBe(state)
    expect(wrapper.get('.meter__text').text()).toBe(`${used} of 100`)
    expect(bar.attributes()).toMatchObject({ min: '0', max: '100', value: `${used}`, 'aria-valuetext': `${used} of 100` })
    expect(bar.attributes('aria-labelledby')).toBe(wrapper.get('.meter__label').attributes('id'))
    expect(wrapper.find('[style]').exists()).toBe(false)
  })

  test('over the limit is danger, with the bar clamped full and the real count in the text', () => {
    const wrapper = meter(200, 100)
    expect(wrapper.get('.meter').attributes('data-state')).toBe('danger')
    expect(wrapper.get('meter').attributes()).toMatchObject({ max: '100', value: '100' })
    expect(wrapper.get('.meter__text').text()).toBe('200 of 100')
  })

  test('at none of a limit is normal, with an empty bar', () => {
    const wrapper = meter(0, 100)
    expect(wrapper.get('.meter').attributes('data-state')).toBe('normal')
    expect(wrapper.get('meter').attributes()).toMatchObject({ max: '100', value: '0' })
    expect(wrapper.get('.meter__text').text()).toBe('0 of 100')
  })

  test('at a limit of 0 is danger, with the bar full even without a user', () => {
    for (const used of [0, 2]) {
      const wrapper = meter(used, 0)
      expect(wrapper.get('.meter').attributes('data-state')).toBe('danger')
      expect(wrapper.get('meter').attributes()).toMatchObject({ max: '1', value: '1' })
      expect(wrapper.get('.meter__text').text()).toBe(`${used} of 0`)
    }
  })

  test('warns at 90% of a limit that is not a multiple of ten', () => {
    expect(meter(8, 9).get('.meter').attributes('data-state')).toBe('normal')
    expect(meter(9, 10).get('.meter').attributes('data-state')).toBe('warning')
  })

  test('without a limit has no bar and says it is unlimited', () => {
    const wrapper = meter(1234, null)
    expect(wrapper.find('meter').exists()).toBe(false)
    expect(wrapper.get('.meter').attributes('data-state')).toBe('normal')
    expect(wrapper.get('.meter__text').text()).toBe('1,234, unlimited')
  })

  test('speaks the language of the page', () => {
    expect(meter(2, 1, 'ru').get('.meter__text').text()).toBe('2 из 1')
    expect(meter(5, null, 'ja').get('.meter__text').text()).toBe('5（上限なし）')
  })
})
