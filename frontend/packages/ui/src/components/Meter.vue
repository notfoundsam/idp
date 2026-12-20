<script setup lang="ts">
import { computed, useId } from 'vue'
import { UI_TEXTS, useI18n } from '../i18n'

export type MeterState = 'normal' | 'warning' | 'danger'

const props = defineProps<{ label: string; used: number; limit: number | null }>()
const { t } = useI18n(UI_TEXTS)
const labelId = useId()

const state = computed<MeterState>(() => {
  if (props.limit === null) return 'normal'
  if (props.used >= props.limit) return 'danger'
  return props.used * 10 >= props.limit * 9 ? 'warning' : 'normal'
})
/** A limit of 0 is reached before the first user, so the bar shows full, as at any other limit reached. */
const max = computed(() => Math.max(props.limit ?? 0, 1))
const text = computed(() =>
  props.limit === null ? t('meter.unlimited', { used: props.used }) : t('meter.usage', { used: props.used, limit: props.limit }),
)
</script>

<template>
  <div class="meter" :class="`meter--${state}`" :data-state="state">
    <span :id="labelId" class="meter__label">{{ label }}</span>
    <meter
      v-if="limit !== null"
      class="meter__bar"
      :aria-labelledby="labelId"
      :aria-valuetext="text"
      min="0"
      :max="max"
      :value="used >= limit ? max : used"
    />
    <span class="meter__text">{{ text }}</span>
  </div>
</template>

<style scoped>
.meter {
  display: grid;
  grid-template-columns: 1fr auto;
  align-items: center;
  gap: var(--space-1) var(--space-3);
  font-size: var(--text-sm);
}

.meter__label {
  color: var(--color-text-muted);
}

.meter__text {
  font-weight: var(--weight-medium);
  font-variant-numeric: tabular-nums;
  text-align: end;
}

.meter__bar {
  grid-column: 1 / -1;
  grid-row: 2;
  width: 100%;
  height: 8px;
  border: 0;
  border-radius: var(--radius-full);
  background: var(--color-surface-muted);
  appearance: none;
}

.meter__bar::-webkit-meter-bar {
  border: 0;
  border-radius: var(--radius-full);
  background: var(--color-gray-200);
}

.meter__bar::-webkit-meter-optimum-value,
.meter__bar::-webkit-meter-suboptimum-value,
.meter__bar::-webkit-meter-even-less-good-value {
  border-radius: var(--radius-full);
  background: var(--meter-color);
}

.meter__bar::-moz-meter-bar {
  border-radius: var(--radius-full);
  background: var(--meter-color);
}

.meter--normal {
  --meter-color: var(--color-accent);
}

.meter--warning {
  --meter-color: var(--color-warning-bar);
}

.meter--warning .meter__text {
  color: var(--color-warning);
}

.meter--danger {
  --meter-color: var(--color-danger-strong);
}

.meter--danger .meter__text {
  color: var(--color-danger);
}
</style>
