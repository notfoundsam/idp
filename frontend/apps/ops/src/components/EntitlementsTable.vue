<script setup lang="ts">
import type { OpsRequestedEntitlements } from '@idp/api-client'
import { computed } from 'vue'
import ComparisonTable from './ComparisonTable.vue'

/** Plan, grants, overrides and products side by side, such as what a tenant holds now against what a request asks for. */
const props = defineProps<{ columns: readonly { label: string; entitlements: OpsRequestedEntitlements | null }[] }>()

const grantsOf = (it: OpsRequestedEntitlements) => (it.grants.length === 0 ? 'none' : [...it.grants].sort().join(', '))
const overridesOf = (it: OpsRequestedEntitlements) => {
  const entries = Object.entries(it.overrides).sort(([a], [b]) => a.localeCompare(b))
  return entries.length === 0 ? 'none' : entries.map(([limit, value]) => `${limit} = ${value}`).join(', ')
}
const productsOf = (it: OpsRequestedEntitlements) => (it.products.length === 0 ? 'none' : it.products.map((product) => product.name).join(', '))

const rows = computed(() =>
  [
    { key: 'plan', label: 'Plan', value: (it: OpsRequestedEntitlements) => it.plan },
    { key: 'grants', label: 'Grants', value: grantsOf },
    { key: 'overrides', label: 'Overrides', value: overridesOf },
    { key: 'products', label: 'Products', value: productsOf },
  ].map(({ key, label, value }) => ({
    key,
    label,
    cells: props.columns.map((column) => (column.entitlements === null ? '—' : value(column.entitlements))),
  })),
)
</script>

<template>
  <ComparisonTable name="entitlements" corner="Entitlement" :labels="columns.map((it) => it.label)" :rows="rows" />
</template>
