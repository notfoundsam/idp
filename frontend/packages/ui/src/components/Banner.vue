<script setup lang="ts">
import { CircleCheck, Info, OctagonExclamationPoint, Sparkles, TriangleExclamationPoint } from '@lucide/vue'
import { computed } from 'vue'

export type BannerVariant = 'info' | 'success' | 'warning' | 'danger' | 'hub'

const props = withDefaults(defineProps<{ variant?: BannerVariant; title?: string }>(), { variant: 'info' })

const ICONS = { info: Info, success: CircleCheck, warning: TriangleExclamationPoint, danger: OctagonExclamationPoint, hub: Sparkles } as const

const icon = computed(() => ICONS[props.variant])
</script>

<template>
  <div class="banner" :class="`banner--${variant}`" :role="variant === 'danger' ? 'alert' : 'status'">
    <component :is="icon" class="banner__icon" :size="20" aria-hidden="true" />
    <div class="banner__body">
      <p v-if="title" class="banner__title">{{ title }}</p>
      <div class="banner__content"><slot /></div>
      <div v-if="$slots.actions" class="banner__actions"><slot name="actions" /></div>
    </div>
  </div>
</template>

<style scoped>
.banner {
  display: flex;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid;
  border-radius: var(--radius-sm);
}

.banner__icon {
  flex: none;
  margin-top: var(--space-0-5);
}

.banner__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
  color: var(--color-text);
}

.banner__title {
  font-weight: var(--weight-bold);
}

.banner__actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.banner--info {
  background: var(--color-info-soft);
  border-color: var(--color-info-border);
  color: var(--color-info);
}

.banner--success {
  background: var(--color-success-soft);
  border-color: var(--color-success-border);
  color: var(--color-success);
}

.banner--warning {
  background: var(--color-warning-soft);
  border-color: var(--color-warning-border);
  color: var(--color-warning);
}

.banner--danger {
  background: var(--color-danger-soft);
  border-color: var(--color-danger-border);
  color: var(--color-danger);
}

.banner--hub {
  background: var(--color-hub-soft);
  border-color: var(--color-hub-border);
  color: var(--color-hub);
}
</style>
