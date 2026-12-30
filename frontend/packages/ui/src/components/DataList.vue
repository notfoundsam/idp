<script lang="ts">
export interface DataColumn<T> {
  readonly key: string
  readonly label: string
  /** The text of the cell, unless the slot `cell-<key>` renders it. */
  readonly value?: (row: T) => string
  /** Keeps the text of the column on one line in the table, such as a date. */
  readonly nowrap?: boolean
}
</script>

<script setup lang="ts" generic="T">
import { UI_TEXTS, useI18n } from '../i18n'
import { useMediaQuery, WIDE } from '../media'
import EmptyState from './EmptyState.vue'
import Menu, { type MenuItem } from './Menu.vue'

const props = defineProps<{
  /** Names the list for assistive technology. */
  label: string
  columns: readonly DataColumn<T>[]
  rows: readonly T[]
  rowKey: (row: T) => string
  /** Names a row in the label of its actions; the key stands in when it is left out. */
  rowName?: (row: T) => string
  /** A row without actions shows no menu. */
  actions?: (row: T) => readonly MenuItem[]
  /** The `data-testid` of every row, in either layout. */
  rowTestId?: string
  /** Marks the row of the user's own thing, such as the session of this browser, with `data-current`. */
  currentRow?: (row: T) => boolean
  /** The state of every row, such as the status of a key, as `data-status`, so tests pick a row by it. */
  rowStatus?: (row: T) => string
  /** Shown in place of the list while there are no rows. */
  emptyTitle: string
  /** The `data-testid` of what shows in place of the list. */
  emptyTestId?: string
}>()
defineSlots<{ [K in `cell-${string}`]?: (props: { row: T }) => unknown }>()

const { t } = useI18n(UI_TEXTS)
const wide = useMediaQuery(WIDE)
const actionsLabel = (row: T) => t('dataList.rowActions', { name: (props.rowName ?? props.rowKey)(row) })
const actionsOf = (row: T) => props.actions?.(row) ?? []
const isCurrent = (row: T) => props.currentRow?.(row) === true
const currentOf = (row: T) => (props.currentRow ? String(isCurrent(row)) : undefined)
</script>

<template>
  <EmptyState v-if="rows.length === 0" :title="emptyTitle" :data-testid="emptyTestId" />
  <div v-else-if="wide" class="data-list__scroll">
    <table class="data-list">
      <caption class="visually-hidden">{{ label }}</caption>
      <thead>
        <tr>
          <th v-for="column in columns" :key="column.key" scope="col">{{ column.label }}</th>
          <th v-if="actions" scope="col" class="data-list__actions"><span class="visually-hidden">{{ t('dataList.actions') }}</span></th>
        </tr>
      </thead>
      <tbody>
        <tr
          v-for="row in rows"
          :key="rowKey(row)"
          :data-testid="rowTestId"
          :data-current="currentOf(row)"
          :data-status="rowStatus?.(row)"
          :class="{ 'data-list__row--current': isCurrent(row) }"
        >
          <td v-for="column in columns" :key="column.key" :class="{ 'data-list__cell--nowrap': column.nowrap }">
            <slot :name="`cell-${column.key}`" :row="row">{{ column.value?.(row) }}</slot>
          </td>
          <td v-if="actions" class="data-list__actions">
            <Menu v-if="actionsOf(row).length > 0" :label="actionsLabel(row)" :items="actionsOf(row)" />
          </td>
        </tr>
      </tbody>
    </table>
  </div>
  <ul v-else class="data-list-cards" :aria-label="label">
    <li
      v-for="row in rows"
      :key="rowKey(row)"
      class="data-list-cards__card"
      :class="{ 'data-list-cards__card--current': isCurrent(row) }"
      :data-testid="rowTestId"
      :data-current="currentOf(row)"
      :data-status="rowStatus?.(row)"
    >
      <dl class="data-list-cards__fields">
        <div v-for="column in columns" :key="column.key" class="data-list-cards__field">
          <dt>{{ column.label }}</dt>
          <dd>
            <slot :name="`cell-${column.key}`" :row="row">{{ column.value?.(row) }}</slot>
          </dd>
        </div>
      </dl>
      <div v-if="actionsOf(row).length > 0" class="data-list-cards__actions">
        <Menu :label="actionsLabel(row)" :items="actionsOf(row)" />
      </div>
    </li>
  </ul>
</template>

<style scoped>
.data-list__scroll {
  overflow-x: auto;
}

.data-list {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--text-sm);
}

.data-list th {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-border);
  color: var(--color-text-muted);
  font-weight: var(--weight-medium);
  text-align: start;
  white-space: nowrap;
}

.data-list td {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-border);
  vertical-align: middle;
  overflow-wrap: anywhere;
}

/* What a cell unfolds stays under its line, beside the other cells of the row. */
.data-list tr:has(details[open]) td {
  vertical-align: top;
}

.data-list .data-list__cell--nowrap {
  white-space: nowrap;
}

.data-list__row--current td:first-child {
  box-shadow: inset var(--marker-width) 0 0 var(--color-accent);
}

.data-list tbody tr:last-child td {
  border-bottom: 0;
}

.data-list .data-list__actions {
  width: 1%;
  text-align: end;
}

.data-list-cards {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: 0;
  list-style: none;
}

.data-list-cards__card {
  display: flex;
  align-items: flex-start;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.data-list-cards__card--current {
  border-color: var(--color-accent);
}

.data-list-cards__fields {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
  margin: 0;
}

.data-list-cards__field {
  display: grid;
  grid-template-columns: minmax(5rem, 3fr) 7fr;
  align-items: baseline;
  gap: var(--space-3);
}

.data-list-cards__field dt {
  color: var(--color-text-muted);
  font-size: var(--text-xs);
}

.data-list-cards__field dd {
  margin: 0;
  min-width: 0;
  overflow-wrap: anywhere;
}

.data-list-cards__actions {
  flex: none;
  margin: calc(-1 * var(--space-2)) calc(-1 * var(--space-2)) 0 0;
}
</style>
