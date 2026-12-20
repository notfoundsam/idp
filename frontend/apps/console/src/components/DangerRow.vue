<script setup lang="ts">
/** One action of a danger zone: what it does, then its button beside it from 640px. Rows below one another are divided by a line. */
defineProps<{ description: string }>()
</script>

<template>
  <div class="danger-row">
    <p class="console-muted">{{ description }}</p>
    <slot />
  </div>
</template>

<style scoped>
.danger-row {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}

.danger-row + .danger-row {
  padding-top: var(--space-3);
  border-top: 1px solid var(--color-border);
}

@media (min-width: 640px) {
  .danger-row {
    flex-direction: row;
    align-items: center;
    justify-content: space-between;
    gap: var(--space-4);
  }

  .danger-row > :deep(button) {
    flex: none;
  }
}
</style>
