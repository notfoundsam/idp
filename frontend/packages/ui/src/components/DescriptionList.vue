<script setup lang="ts">
/** Labels with their values: each `<div>` of the slot holds a `<dt>` and a `<dd>`, one above the other on a phone, side by side from 640px. */
defineSlots<{ default?: () => unknown }>()
</script>

<template>
  <dl class="description-list"><slot /></dl>
</template>

<style scoped>
.description-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.description-list > :slotted(div) {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.description-list :slotted(dt) {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.description-list :slotted(dd) {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

@media (min-width: 640px) {
  .description-list > :slotted(div) {
    display: grid;
    grid-template-columns: minmax(10rem, 1fr) 3fr;
    gap: var(--space-4);
  }
}
</style>
