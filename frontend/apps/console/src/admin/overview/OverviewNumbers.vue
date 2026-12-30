<script setup lang="ts">
import type { Overview } from '@idp/api-client'
import { useI18n } from '@idp/ui'
import { computed } from 'vue'
import { CONSOLE_TEXTS } from '../../i18n'

/** How big the organisation is. Each number leads to the list it counts. */
const props = defineProps<{ overview: Overview }>()
const { t, n } = useI18n(CONSOLE_TEXTS)

const numbers = computed(() => [
  { page: 'users', label: t('overview.activeUsers'), value: props.overview.users.ACTIVE, query: { status: 'ACTIVE' } },
  { page: 'groups', label: t('nav.groups'), value: props.overview.groups },
  { page: 'service-providers', label: t('nav.serviceProviders'), value: props.overview.serviceProviders },
])
</script>

<template>
  <ul class="numbers" :aria-label="t('overview.numbers')">
    <li v-for="{ page, label, value, query } in numbers" :key="page">
      <RouterLink :to="{ name: page, query }" class="numbers__card" data-testid="overview-number">
        <span class="numbers__label">{{ label }}</span>
        <span class="numbers__value">{{ n(value) }}</span>
      </RouterLink>
    </li>
  </ul>
</template>

<style scoped>
.numbers {
  display: grid;
  gap: var(--space-2);
  padding: 0;
  list-style: none;
}

.numbers__card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  min-height: var(--target-min);
  padding: var(--space-2) var(--space-4);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
  color: var(--color-text);
  text-decoration: none;
}

.numbers__card:hover {
  border-color: var(--color-accent);
}

.numbers__label {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.numbers__value {
  font-size: var(--text-xl);
  font-weight: var(--weight-bold);
}

@media (min-width: 640px) {
  .numbers {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: var(--space-6);
  }

  .numbers__card {
    flex-direction: column;
    align-items: flex-start;
    gap: var(--space-1);
    padding: var(--space-4);
  }
}
</style>
