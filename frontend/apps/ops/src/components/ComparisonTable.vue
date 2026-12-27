<script setup lang="ts">
import { computed } from 'vue'

/** Values side by side, a row for each and the rows that differ marked, such as what holds now against what is asked for. */
const props = defineProps<{ name: string; corner: string; labels: readonly string[]; rows: readonly { key: string; label: string; cells: readonly string[] }[] }>()

const marked = computed(() => props.rows.map((row) => ({ ...row, differs: new Set(row.cells).size > 1 })))
</script>

<template>
  <div class="comparison__scroll">
    <table class="comparison" :data-testid="name">
      <thead>
        <tr>
          <th scope="col"><span class="visually-hidden">{{ corner }}</span></th>
          <th v-for="label in labels" :key="label" scope="col">{{ label }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in marked" :key="row.key" :data-testid="`${name}-${row.key}`" :class="{ 'comparison__row--differs': row.differs }">
          <th scope="row">{{ row.label }}</th>
          <td v-for="(cell, index) in row.cells" :key="index">{{ cell }}</td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
.comparison__scroll {
  overflow-x: auto;
}

.comparison {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--text-sm);
}

.comparison th,
.comparison td {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-border);
  text-align: left;
  vertical-align: top;
  overflow-wrap: anywhere;
}

.comparison thead th {
  color: var(--color-text-muted);
  font-weight: var(--weight-medium);
}

.comparison__row--differs td {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
  font-weight: var(--weight-medium);
}
</style>
