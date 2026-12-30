import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import { createI18n } from '../i18n'
import ListPager from './ListPager.vue'

const pager = (page: number, total: number) =>
  mount(ListPager, {
    props: { page, size: 50, total },
    global: { plugins: [createI18n({ languages: ['en'], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })] },
  })

describe('the pager', () => {
  test('says which part of the list shows and asks for the pages beside it', async () => {
    const wrapper = pager(2, 1241)
    expect(wrapper.get('nav').attributes('aria-label')).toBe('Pages')
    expect(wrapper.get('[data-testid="pager-range"]').text()).toBe('51–100 of 1,241')
    const [back, next] = wrapper.findAll('button')
    await back?.trigger('click')
    await next?.trigger('click')
    expect(wrapper.emitted('go')).toEqual([[1], [3]])
  })

  test('stops at both ends', () => {
    const disabled = (page: number) => pager(page, 101).findAll('button').map((it) => it.attributes('disabled') !== undefined)
    expect(disabled(1)).toEqual([true, false])
    expect(disabled(3)).toEqual([false, true])
    expect(pager(3, 101).get('[data-testid="pager-range"]').text()).toBe('101–101 of 101')
  })

  test.each([0, 1, 50])('is not there for a list of %i, which fits on one page', (total) => {
    expect(pager(1, total).find('nav').exists()).toBe(false)
  })
})
