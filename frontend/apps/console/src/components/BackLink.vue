<script setup lang="ts">
import { ArrowLeft } from '@lucide/vue'
import type { RouteLocationRaw } from 'vue-router'

/** Leads from a card back to the list it was opened from. */
defineProps<{ to: RouteLocationRaw }>()
</script>

<template>
  <RouterLink class="back-link" :to="to">
    <ArrowLeft :size="16" aria-hidden="true" />
    <slot />
  </RouterLink>
</template>

<style scoped>
.back-link {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  min-height: var(--target-min);
  margin-bottom: var(--space-2);
}
</style>
