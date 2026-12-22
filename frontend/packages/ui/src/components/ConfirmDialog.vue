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
const error = ref<unknown>(null)

watch(open, (opened) => {
  if (opened) error.value = null
})

function changed(opened: boolean) {
  if (!busy.value) open.value = opened
}

async function confirm() {
  busy.value = true
  error.value = null
  try {
    await props.action()
    open.value = false
  } catch (thrown) {
    error.value = thrown
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <AlertDialogRoot :open="open" @update:open="changed">
    <AlertDialogTrigger v-if="$slots.trigger" as-child><slot name="trigger" /></AlertDialogTrigger>
    <AlertDialogPortal>
      <AlertDialogOverlay class="overlay" />
      <AlertDialogContent class="sheet confirm" :class="{ 'confirm--danger': danger }" :aria-busy="busy ? 'true' : undefined">
        <div class="confirm__header">
          <TriangleAlert v-if="danger" class="confirm__icon" :size="24" aria-hidden="true" />
          <AlertDialogTitle class="confirm__title">{{ title }}</AlertDialogTitle>
        </div>
        <AlertDialogDescription as="div" class="confirm__consequence"><slot /></AlertDialogDescription>
        <div v-if="error !== null" class="confirm__error">
          <slot name="error" :error="error">
            <p role="alert">{{ t('problem.unexpected') }}</p>
          </slot>
        </div>
        <footer class="sheet__actions">
          <AlertDialogCancel as-child>
            <Button :disabled="busy">{{ t('dialog.cancel') }}</Button>
          </AlertDialogCancel>
          <Button :variant="danger ? 'danger' : 'primary'" :loading="busy" @click="confirm">{{ confirmLabel }}</Button>
        </footer>
      </AlertDialogContent>
    </AlertDialogPortal>
  </AlertDialogRoot>
</template>

<style scoped src="./overlay.css"></style>

<style scoped>
.confirm {
  --sheet-width: 28rem;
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
</style>
