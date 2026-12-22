<script setup lang="ts">
import { UI_TEXTS, useI18n } from './i18n'

defineProps<{ codes: readonly string[] }>()
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <p>{{ t('recoveryCodes.advice') }}</p>
  <ol class="recovery-codes" data-testid="recovery-codes">
    <li v-for="code in codes" :key="code">
      <code>{{ code }}</code>
    </li>
  </ol>
</template>

<style scoped>
.recovery-codes {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(9rem, 1fr));
  gap: var(--space-2) var(--space-4);
  padding: var(--space-3) var(--space-4) var(--space-3) var(--space-8);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
}

.recovery-codes code {
  font-size: var(--text-base);
  overflow-wrap: anywhere;
}
</style>
