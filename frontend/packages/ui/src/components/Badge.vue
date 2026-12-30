<script setup lang="ts">
export type BadgeVariant = 'neutral' | 'accent' | 'success' | 'warning' | 'danger' | 'hub'

withDefaults(defineProps<{ variant?: BadgeVariant }>(), { variant: 'neutral' })
</script>

<template>
  <span class="badge" :class="`badge--${variant}`"><slot /></span>
</template>

<style scoped>
.badge {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: var(--space-1);
  padding: var(--space-0-5) var(--space-2);
  border-radius: var(--radius-full);
  font-size: var(--text-xs);
  font-weight: var(--weight-bold);
  line-height: var(--leading);
  white-space: nowrap;
}

.badge--neutral {
  background: var(--color-surface-muted);
  color: var(--color-text-muted);
}

.badge--accent {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
}

.badge--success {
  background: var(--color-success-soft);
  color: var(--color-success);
}

.badge--warning {
  background: var(--color-warning-soft);
  color: var(--color-warning);
}

.badge--danger {
  background: var(--color-danger-soft);
  color: var(--color-danger);
}

.badge--hub {
  background: var(--color-hub-badge);
  color: var(--color-hub);
}
</style>
