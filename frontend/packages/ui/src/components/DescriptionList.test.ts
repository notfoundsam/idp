import { mount } from '@vue/test-utils'
import { describe, expect, test } from 'vitest'
import DescriptionList from './DescriptionList.vue'

describe('the description list', () => {
  test('is a list of the labels and values of its slot', () => {
    const wrapper = mount(DescriptionList, {
      slots: { default: '<div><dt>Name</dt><dd>Alice</dd></div><div><dt>Role</dt><dd>Admin</dd></div>' },
    })
    const list = wrapper.get('dl')
    expect(list.findAll('dt').map((it) => it.text())).toEqual(['Name', 'Role'])
    expect(list.findAll('dd').map((it) => it.text())).toEqual(['Alice', 'Admin'])
    expect(wrapper.find('[style]').exists()).toBe(false)
  })
})
