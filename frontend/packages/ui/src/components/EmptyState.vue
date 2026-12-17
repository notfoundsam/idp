<script setup lang="ts">
import { Inbox } from '@lucide/vue'

defineProps<{ title: string; description?: string }>()
</script>

<template>
  <div class="empty-state">
    <Inbox class="empty-state__icon" :size="32" aria-hidden="true" />
    <p class="empty-state__title">{{ title }}</p>
    <p v-if="description" class="empty-state__description">{{ description }}</p>
    <div v-if="$slots.actions" class="empty-state__actions"><slot name="actions" /></div>
  </div>
</template>

<style scoped>
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-8) var(--space-4);
  text-align: center;
}

.empty-state__icon {
  color: var(--color-text-subtle);
}

.empty-state__title {
  font-weight: var(--weight-bold);
}

.empty-state__description {
  max-width: 40ch;
  color: var(--color-text-muted);
}

.empty-state__actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: var(--space-2);
  margin-top: var(--space-2);
}
</style>
