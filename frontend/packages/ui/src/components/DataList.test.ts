import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, test } from 'vitest'
import { h } from 'vue'
import { createI18n } from '../i18n'
import { MATCH_MEDIA, WIDE, type MatchMedia } from '../media'
import DataList, { type DataColumn } from './DataList.vue'
import type { MenuItem } from './Menu.vue'

interface Service {
  id: string
  name: string
  entityId: string
  users: number
}

const services: Service[] = [
  { id: 's1', name: 'Wiki', entityId: 'https://wiki.example.com', users: 12 },
  { id: 's2', name: 'Payroll', entityId: 'https://payroll.example.com', users: 3 },
]

const columns: DataColumn<Service>[] = [
  { key: 'name', label: 'Name', value: (it) => it.name },
  { key: 'entityId', label: 'EntityID', value: (it) => it.entityId },
  { key: 'users', label: 'Users' },
]

const removed: string[] = []
const actions = (service: Service): MenuItem[] => [{ label: 'Remove', danger: true, select: () => removed.push(service.id) }]

/** A viewport whose width a test sets, and changes, in place of the window. */
function viewport(wide: boolean) {
  const listeners = new Set<(event: MediaQueryListEvent) => void>()
  const queries: string[] = []
  const media: MatchMedia = (query) => {
    queries.push(query)
    return {
      get matches() {
        return wide
      },
      addEventListener: (_: string, listener: (event: MediaQueryListEvent) => void) => listeners.add(listener),
      removeEventListener: (_: string, listener: (event: MediaQueryListEvent) => void) => listeners.delete(listener),
    } as ReturnType<MatchMedia>
  }
  const resize = (to: boolean) => {
    wide = to
    for (const listener of listeners) listener({ matches: to } as MediaQueryListEvent)
  }
  return { media, queries, listeners, resize }
}

const i18n = () => createI18n({ languages: ['en'], storage: () => ({ getItem: () => null, setItem: () => {} }) }, { strict: true })

function mountList(props: { rows?: Service[]; withActions?: boolean; actionsOf?: typeof actions; media?: MatchMedia } = {}) {
  return mount(DataList<Service>, {
    props: {
      label: 'Services',
      columns,
      rows: props.rows ?? services,
      rowKey: (it: Service) => it.id,
      rowName: (it: Service) => it.name,
      actions: props.withActions === false ? undefined : (props.actionsOf ?? actions),
      emptyTitle: 'No services yet',
    },
    slots: { 'cell-users': ({ row }: { row: Service }) => h('strong', `${row.users} users`) },
    attachTo: document.body,
    global: { plugins: [i18n()], provide: props.media ? { [MATCH_MEDIA as symbol]: props.media } : {} },
  })
}

afterEach(async () => {
  removed.length = 0
  await new Promise((resolve) => setTimeout(resolve))
  document.body.replaceChildren()
})

describe('the data list', () => {
  test('is a table by default, with a caption, a header per column, the slot of a cell and a menu per row', () => {
    const wrapper = mountList()
    const table = wrapper.get('table')
    expect(table.get('caption').text()).toBe('Services')
    expect(table.findAll('th').map((it) => it.text())).toEqual(['Name', 'EntityID', 'Users', 'Actions'])
    expect(table.findAll('th').every((it) => it.attributes('scope') === 'col')).toBe(true)
    const rows = table.findAll('tbody tr')
    expect(rows.map((row) => row.findAll('td').slice(0, 3).map((it) => it.text()))).toEqual([
      ['Wiki', 'https://wiki.example.com', '12 users'],
      ['Payroll', 'https://payroll.example.com', '3 users'],
    ])
    expect(rows[0]?.find('strong').exists()).toBe(true)
    expect(wrapper.findAll('button[aria-haspopup="menu"]').map((it) => it.attributes('aria-label'))).toEqual(['Actions for Wiki', 'Actions for Payroll'])
    expect(wrapper.find('ul').exists()).toBe(false)
    expect(wrapper.find('[style]').exists()).toBe(false)
    wrapper.unmount()
  })

  test('keeps on one line only the column that asks for it', () => {
    const wrapper = mount(DataList<Service>, {
      props: {
        label: 'Services',
        columns: [{ key: 'name', label: 'Name', value: (it: Service) => it.name }, { key: 'id', label: 'ID', nowrap: true, value: (it: Service) => it.id }],
        rows: services,
        rowKey: (it: Service) => it.id,
        emptyTitle: 'No services yet',
      },
      global: { plugins: [i18n()] },
    })
    expect(wrapper.findAll('tbody tr:first-child td').map((it) => it.classes())).toEqual([[], ['data-list__cell--nowrap']])
  })

  test('asks for the breakpoint of 640px and is a table when it matches', () => {
    const screen = viewport(true)
    const wrapper = mountList({ media: screen.media })
    expect(screen.queries).toEqual([WIDE])
    expect(WIDE).toBe('(min-width: 640px)')
    expect(wrapper.find('table').exists()).toBe(true)
    wrapper.unmount()
  })

  test('below 640px is a list of cards with a label and a value per column and the same menu per row', () => {
    const wrapper = mountList({ media: viewport(false).media })
    expect(wrapper.find('table').exists()).toBe(false)
    const list = wrapper.get('ul')
    expect(list.attributes('aria-label')).toBe('Services')
    const cards = list.findAll('li')
    expect(cards).toHaveLength(2)
    expect(cards[0]?.findAll('dt').map((it) => it.text())).toEqual(['Name', 'EntityID', 'Users'])
    expect(cards[0]?.findAll('dd').map((it) => it.text())).toEqual(['Wiki', 'https://wiki.example.com', '12 users'])
    expect(cards[1]?.get('button[aria-haspopup="menu"]').attributes('aria-label')).toBe('Actions for Payroll')
    wrapper.unmount()
  })

  test('follows the viewport when it crosses the breakpoint, and stops listening when it goes', async () => {
    const screen = viewport(true)
    const wrapper = mountList({ media: screen.media })
    screen.resize(false)
    await flushPromises()
    expect(wrapper.find('table').exists()).toBe(false)
    expect(wrapper.find('ul').exists()).toBe(true)
    screen.resize(true)
    await flushPromises()
    expect(wrapper.find('table').exists()).toBe(true)
    wrapper.unmount()
    expect(screen.listeners.size).toBe(0)
  })

  test('runs the action a row menu offers on that row', async () => {
    const wrapper = mountList()
    const trigger = wrapper.findAll<HTMLButtonElement>('button[aria-haspopup="menu"]')[1]?.element
    trigger?.focus()
    trigger?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }))
    await flushPromises()
    document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }))
    await flushPromises()
    expect(removed).toEqual(['s2'])
    wrapper.unmount()
  })

  test('without actions has no actions column and no menus', () => {
    for (const media of [viewport(true).media, viewport(false).media]) {
      const wrapper = mountList({ withActions: false, media })
      expect(wrapper.find('button').exists()).toBe(false)
      expect(wrapper.findAll('th').map((it) => it.text())).not.toContain('Actions')
      wrapper.unmount()
    }
  })

  test('marks every row with its test id and status, and the current one with data-current, in both layouts', () => {
    for (const media of [viewport(true).media, viewport(false).media]) {
      const wrapper = mount(DataList<Service>, {
        props: {
          label: 'Services',
          columns,
          rows: services,
          rowKey: (it: Service) => it.id,
          rowTestId: 'service',
          currentRow: (it: Service) => it.id === 's2',
          rowStatus: (it: Service) => (it.users > 5 ? 'BUSY' : 'QUIET'),
          emptyTitle: 'No services yet',
        },
        global: { plugins: [i18n()], provide: { [MATCH_MEDIA as symbol]: media } },
      })
      const rows = wrapper.findAll('[data-testid="service"]')
      expect(rows.map((it) => it.attributes('data-current'))).toEqual(['false', 'true'])
      expect(rows.map((it) => it.classes().some((name) => name.endsWith('--current')))).toEqual([false, true])
      expect(rows.map((it) => it.attributes('data-status'))).toEqual(['BUSY', 'QUIET'])
      expect(rows[1]?.text()).toContain('Payroll')
      wrapper.unmount()
    }
  })

  test('leaves out the test id, the status and data-current unless asked', () => {
    const wrapper = mountList()
    expect(wrapper.find('[data-testid]').exists()).toBe(false)
    expect(wrapper.find('[data-current]').exists()).toBe(false)
    expect(wrapper.find('.data-list__row--current').exists()).toBe(false)
    expect(wrapper.find('[data-status]').exists()).toBe(false)
    wrapper.unmount()
  })

  test('shows no menu for a row without actions, in both layouts', () => {
    for (const media of [viewport(true).media, viewport(false).media]) {
      const wrapper = mountList({ media, actionsOf: (service) => (service.id === 's1' ? [] : actions(service)) })
      expect(wrapper.findAll('button[aria-haspopup="menu"]').map((it) => it.attributes('aria-label'))).toEqual(['Actions for Payroll'])
      wrapper.unmount()
    }
  })

  test('names a row by its key when it has no name', () => {
    const wrapper = mount(DataList<Service>, {
      props: { label: 'Services', columns, rows: services, rowKey: (it: Service) => it.id, actions, emptyTitle: 'No services yet' },
      global: { plugins: [i18n()] },
    })
    expect(wrapper.get('button[aria-haspopup="menu"]').attributes('aria-label')).toBe('Actions for s1')
  })

  test('without rows shows the empty state in both layouts', () => {
    for (const media of [viewport(true).media, viewport(false).media]) {
      const wrapper = mountList({ rows: [], media })
      expect(wrapper.find('table').exists()).toBe(false)
      expect(wrapper.find('ul').exists()).toBe(false)
      expect(wrapper.get('.empty-state__title').text()).toBe('No services yet')
      expect(wrapper.find('[data-testid]').exists()).toBe(false)
      wrapper.unmount()
    }
  })

  test('gives the empty state the test id it is asked for', () => {
    const wrapper = mount(DataList<Service>, {
      props: { label: 'Services', columns, rows: [], rowKey: (it: Service) => it.id, emptyTitle: 'No services yet', emptyTestId: 'no-services' },
      global: { plugins: [i18n()] },
    })
    expect(wrapper.get('[data-testid="no-services"]').text()).toBe('No services yet')
  })
})
