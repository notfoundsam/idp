<script setup lang="ts">
import { useTemplateRef } from 'vue'

defineProps<{ title: string; description?: string }>()
const heading = useTemplateRef<HTMLHeadingElement>('heading')

/** Takes the focus for a page whose action removed the control that had it, so a keyboard or a screen reader stays on the page. */
defineExpose({ focus: () => heading.value?.focus() })
</script>

<template>
  <header class="page-header">
    <div class="page-header__heading">
      <h1 ref="heading" class="page-header__title" tabindex="-1">{{ title }}</h1>
      <p v-if="description" class="page-header__description">{{ description }}</p>
      <slot name="meta" />
    </div>
    <div v-if="$slots.actions" class="page-header__actions"><slot name="actions" /></div>
  </header>
</template>

<style scoped>
.page-header {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  margin-bottom: var(--space-6);
}

.page-header__heading {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
}

.page-header__description {
  color: var(--color-text-muted);
}

.page-header__actions {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.page-header__actions > :deep(*) {
  width: 100%;
}

@media (min-width: 640px) {
  .page-header {
    flex-direction: row;
    align-items: flex-start;
    justify-content: space-between;
  }

  .page-header__actions {
    flex: none;
    flex-direction: row;
  }

  .page-header__actions > :deep(*) {
    width: auto;
  }
}
</style>
