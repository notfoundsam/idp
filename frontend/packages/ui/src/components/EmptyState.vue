<script setup lang="ts">
import { Inbox } from '@lucide/vue'

defineProps<{ title: string }>()
</script>

<template>
  <div class="empty-state">
    <Inbox class="empty-state__icon" :size="32" aria-hidden="true" />
    <p class="empty-state__title">{{ title }}</p>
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
</style>
