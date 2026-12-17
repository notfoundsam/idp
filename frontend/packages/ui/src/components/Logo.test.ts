import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import { createI18n } from '../i18n'
import Logo from './Logo.vue'

describe('the logo', () => {
  const global = (language: string) => ({
    plugins: [createI18n({ languages: [language], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })],
  })

  test('is an inline SVG image named in the language of the page, drawn by presentation attributes only', () => {
    const wrapper = mount(Logo, { global: global('en') })
    const svg = wrapper.get('svg')
    expect(svg.attributes()).toMatchObject({ role: 'img', 'aria-label': 'Identity provider', width: '32', height: '32', viewBox: '0 0 32 32' })
    expect(wrapper.find('[style]').exists()).toBe(false)
    expect(wrapper.find('style').exists()).toBe(false)
    expect(wrapper.findAll('rect, path, circle').every((it) => it.attributes('fill') !== undefined)).toBe(true)
    expect(mount(Logo, { global: global('ja') }).get('svg').attributes('aria-label')).toBe('ID プロバイダー')
  })

  test('takes a size', () => {
    expect(mount(Logo, { props: { size: 24 }, global: global('en') }).get('svg').attributes()).toMatchObject({ width: '24', height: '24' })
  })
})
