<script setup lang="ts">
import { TriangleAlert } from '@lucide/vue'
import {
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogOverlay,
  AlertDialogPortal,
  AlertDialogRoot,
  AlertDialogTitle,
  AlertDialogTrigger,
} from 'reka-ui'
import { ref, watch } from 'vue'
import { UI_TEXTS, useI18n } from '../i18n'
import Button from './Button.vue'

const props = withDefaults(
  defineProps<{
    title: string
    confirmLabel: string
    /** Runs on confirm; the dialog stays open and busy until it settles, closes when it resolves and shows why when it rejects. */
    action: () => Promise<unknown>
    danger?: boolean
  }>(),
  { danger: false },
)
const open = defineModel<boolean>('open', { default: false })
defineSlots<{
  trigger?: () => unknown
  default?: () => unknown
  error?: (props: { error: unknown }) => unknown
}>()
const { t } = useI18n(UI_TEXTS)

const busy = ref(false)
const failed = ref(false)
const error = ref<unknown>(null)

watch(open, (opened) => {
  if (opened) {
    failed.value = false
    error.value = null
  }
})

function changed(opened: boolean) {
  if (!busy.value) open.value = opened
}

async function confirm() {
  busy.value = true
  failed.value = false
  try {
    await props.action()
    open.value = false
  } catch (thrown) {
    error.value = thrown
    failed.value = true
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <AlertDialogRoot :open="open" @update:open="changed">
    <AlertDialogTrigger v-if="$slots.trigger" as-child><slot name="trigger" /></AlertDialogTrigger>
    <AlertDialogPortal>
      <AlertDialogOverlay class="confirm-overlay" />
      <AlertDialogContent class="confirm" :class="{ 'confirm--danger': danger }" :aria-busy="busy ? 'true' : undefined">
        <div class="confirm__header">
          <TriangleAlert v-if="danger" class="confirm__icon" :size="24" aria-hidden="true" />
          <AlertDialogTitle class="confirm__title">{{ title }}</AlertDialogTitle>
        </div>
        <AlertDialogDescription as="div" class="confirm__consequence"><slot /></AlertDialogDescription>
        <div v-if="failed" class="confirm__error">
          <slot name="error" :error="error">
            <p role="alert">{{ t('problem.unexpected') }}</p>
          </slot>
        </div>
        <footer class="confirm__actions">
          <AlertDialogCancel as-child>
            <Button :disabled="busy">{{ t('dialog.cancel') }}</Button>
          </AlertDialogCancel>
          <Button :variant="danger ? 'danger' : 'primary'" :loading="busy" @click="confirm">{{ confirmLabel }}</Button>
        </footer>
      </AlertDialogContent>
    </AlertDialogPortal>
  </AlertDialogRoot>
</template>

<style scoped>
.confirm-overlay {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: rgb(15 23 42 / 0.5);
}

.confirm {
  position: fixed;
  inset: auto 0 0;
  z-index: 50;
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  max-height: 90dvh;
  padding: var(--space-4);
  overflow-y: auto;
  background: var(--color-surface);
  border-radius: var(--radius-lg) var(--radius-lg) 0 0;
  box-shadow: var(--shadow-lg);
}

.confirm__header {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}

.confirm__icon {
  flex: none;
  color: var(--color-danger);
}

.confirm__title {
  font-size: var(--text-lg);
}

.confirm__consequence {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  color: var(--color-text-muted);
}

.confirm__error {
  padding: var(--space-3);
  background: var(--color-danger-soft);
  border: 1px solid var(--color-danger-border);
  border-radius: var(--radius-sm);
  color: var(--color-danger);
}

.confirm__actions {
  display: flex;
  flex-direction: column-reverse;
  gap: var(--space-2);
}

@media (min-width: 640px) {
  .confirm {
    inset: 50% auto auto 50%;
    width: min(28rem, calc(100vw - 2 * var(--space-6)));
    padding: var(--space-6);
    border-radius: var(--radius-lg);
    transform: translate(-50%, -50%);
  }

  .confirm__actions {
    flex-direction: row;
    justify-content: flex-end;
  }
}
</style>
