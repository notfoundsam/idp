<script setup lang="ts">
import { useMediaQuery, WIDE } from '../media'
import Badge from './Badge.vue'

/** The fields that narrow a list, in a row above it. On a phone they fold behind [label], so the list stays in sight. */
defineProps<{
  label: string
  /** How many of the fields narrow the list now. */
  active: number
}>()
defineEmits<{ submit: [] }>()
defineSlots<{ default: () => unknown; actions?: () => unknown }>()

const wide = useMediaQuery(WIDE)
</script>

<template>
  <component :is="wide ? 'div' : 'details'" class="filter-bar">
    <summary v-if="!wide" class="filter-bar__summary">
      {{ label }}
      <Badge v-if="active > 0" variant="accent">{{ active }}</Badge>
    </summary>
    <form class="filter-bar__form" role="search" :aria-label="label" @submit.prevent="$emit('submit')">
      <div class="filter-bar__fields"><slot /></div>
      <div v-if="$slots.actions" class="filter-bar__actions"><slot name="actions" /></div>
    </form>
  </component>
</template>

<style scoped>
.filter-bar__summary {
  min-height: var(--target-min);
  padding: var(--space-2) 0;
  cursor: pointer;
  font-weight: var(--weight-medium);
}

.filter-bar__form {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: var(--space-3) var(--space-4);
}

.filter-bar__fields {
  display: grid;
  flex: 1 1 20rem;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 9rem), 1fr));
  align-items: end;
  gap: var(--space-3) var(--space-4);
}

.filter-bar__actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
</style>
