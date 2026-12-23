<script setup lang="ts">
import type { OpsRequestedEntitlements } from '@idp/api-client'
import { computed } from 'vue'

/** Plan, grants and overrides side by side, such as what a tenant holds now against what a request asks for. */
const props = defineProps<{ columns: readonly { label: string; entitlements: OpsRequestedEntitlements | null }[] }>()

const grantsOf = (it: OpsRequestedEntitlements) => (it.grants.length === 0 ? 'none' : [...it.grants].sort().join(', '))
const overridesOf = (it: OpsRequestedEntitlements) => {
  const entries = Object.entries(it.overrides).sort(([a], [b]) => a.localeCompare(b))
  return entries.length === 0 ? 'none' : entries.map(([limit, value]) => `${limit} = ${value}`).join(', ')
}

const rows = computed(() =>
  [
    { key: 'plan', label: 'Plan', value: (it: OpsRequestedEntitlements) => it.plan },
    { key: 'grants', label: 'Grants', value: grantsOf },
    { key: 'overrides', label: 'Overrides', value: overridesOf },
  ].map((row) => {
    const cells = props.columns.map((column) => (column.entitlements === null ? '—' : row.value(column.entitlements)))
    return { key: row.key, label: row.label, cells, differs: new Set(cells).size > 1 }
  }),
)
</script>

<template>
  <div class="entitlements__scroll">
    <table class="entitlements" data-testid="entitlements">
      <thead>
        <tr>
          <th scope="col"><span class="visually-hidden">Entitlement</span></th>
          <th v-for="column in columns" :key="column.label" scope="col">{{ column.label }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in rows" :key="row.key" :data-testid="`entitlements-${row.key}`" :class="{ 'entitlements__row--differs': row.differs }">
          <th scope="row">{{ row.label }}</th>
          <td v-for="(cell, index) in row.cells" :key="index">{{ cell }}</td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
.entitlements__scroll {
  overflow-x: auto;
}

.entitlements {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--text-sm);
}

.entitlements th,
.entitlements td {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-border);
  text-align: left;
  vertical-align: top;
}

.entitlements thead th {
  color: var(--color-text-muted);
  font-weight: var(--weight-medium);
}

.entitlements__row--differs td {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
  font-weight: var(--weight-medium);
}
</style>
