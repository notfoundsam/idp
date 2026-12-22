<script setup lang="ts">
import { LoaderCircle } from '@lucide/vue'

withDefaults(
  defineProps<{
    variant?: 'primary' | 'secondary' | 'danger' | 'ghost'
    type?: 'button' | 'submit'
    loading?: boolean
    disabled?: boolean
    block?: boolean
    /** Makes it a link that looks like a button, such as one to a web page. */
    href?: string
  }>(),
  { variant: 'secondary', type: 'button', loading: false, disabled: false, block: false },
)
</script>

<template>
  <a v-if="href" :href="href" class="button" :class="[`button--${variant}`, { 'button--block': block }]"><slot /></a>
  <button
    v-else
    :type="type"
    class="button"
    :class="[`button--${variant}`, { 'button--block': block, 'button--loading': loading }]"
    :disabled="disabled || loading"
    :aria-busy="loading ? 'true' : undefined"
  >
    <LoaderCircle v-if="loading" class="button__spinner" :size="18" aria-hidden="true" />
    <slot />
  </button>
</template>

<style scoped>
.button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: var(--space-2);
  min-height: var(--target-min);
  padding: var(--space-2) var(--space-4);
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  font-size: var(--text-base);
  font-weight: var(--weight-medium);
  line-height: var(--leading-tight);
  text-align: center;
  text-decoration: none;
  transition:
    background-color var(--duration),
    border-color var(--duration);
}

.button--block {
  display: flex;
  width: 100%;
}

.button--primary {
  background: var(--color-accent);
  color: var(--color-on-accent);
}

.button--primary:hover:not(:disabled) {
  background: var(--color-accent-hover);
}

.button--secondary {
  background: var(--color-surface);
  border-color: var(--color-border-strong);
  color: var(--color-text);
}

.button--secondary:hover:not(:disabled) {
  background: var(--color-surface-muted);
}

.button--danger {
  background: var(--color-danger-strong);
  color: var(--color-on-accent);
}

.button--danger:hover:not(:disabled) {
  background: var(--color-danger);
}

.button--ghost {
  background: transparent;
  color: var(--color-accent);
}

.button--ghost:hover:not(:disabled) {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
}

.button:disabled:not(.button--loading) {
  opacity: 0.55;
}

.button--loading {
  cursor: progress;
}

.button__spinner {
  flex: none;
  animation: button-spin 0.8s linear infinite;
}

@keyframes button-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
