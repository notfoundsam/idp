<script setup lang="ts">
import { computed } from 'vue'

/** Every page names its environment, so an operator never takes production for staging. Production, or an unknown one, is red. */
const props = defineProps<{ label: string | null }>()

const production = computed(() => props.label === null || props.label.trim().toLowerCase() === 'production')
</script>

<template>
  <div class="environment" :class="{ 'environment--production': production }" data-testid="environment-banner" role="note">
    <template v-if="label === null">Environment unknown: act as in production</template>
    <template v-else>
      Environment: <strong>{{ label }}</strong>
    </template>
  </div>
</template>

<style scoped>
.environment {
  position: sticky;
  top: 0;
  z-index: var(--z-bar);
  padding: var(--space-1) var(--space-4);
  background: var(--color-warning-soft);
  border-bottom: 1px solid var(--color-warning-border);
  color: var(--color-warning);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
  text-align: center;
}

.environment--production {
  background: var(--color-danger);
  border-bottom-color: var(--color-danger);
  color: var(--color-on-accent);
}
</style>
