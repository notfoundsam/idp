<script setup lang="ts">
import { Banner, useI18n } from '@idp/ui'
import { CONSOLE_TEXTS } from '../../i18n'
import type { ShownFeature } from '../entitlements'

export interface ReadOnlySetting {
  readonly label: string
  readonly value: string
}

/** Settings saved under a plan that included changing them: they stay in effect, so the page shows them, but only as text. */
defineProps<{ feature: ShownFeature; settings: readonly ReadOnlySetting[] }>()
defineSlots<{ default?: () => unknown }>()

const { t } = useI18n(CONSOLE_TEXTS)
</script>

<template>
  <div class="read-only" data-testid="read-only-settings">
    <Banner variant="hub" :title="t('hub.available')" data-testid="hub-banner">
      {{ t(`hub.feature.${feature}` as const) }} {{ t('hub.readOnly') }}
    </Banner>
    <dl class="read-only__values">
      <div v-for="setting in settings" :key="setting.label" class="read-only__setting">
        <dt>{{ setting.label }}</dt>
        <dd>{{ setting.value }}</dd>
      </div>
    </dl>
    <div v-if="$slots.default" class="read-only__actions"><slot /></div>
  </div>
</template>

<style scoped>
.read-only {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.read-only__values {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.read-only__setting {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.read-only__setting dt {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.read-only__setting dd {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.read-only__actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

@media (min-width: 640px) {
  .read-only__setting {
    display: grid;
    grid-template-columns: minmax(10rem, 1fr) 2fr;
    gap: var(--space-4);
  }
}
</style>
