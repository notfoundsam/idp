<script setup lang="ts">
import { X } from '@lucide/vue'
import { DialogClose, DialogContent, DialogDescription, DialogOverlay, DialogPortal, DialogRoot, DialogTitle, DialogTrigger } from 'reka-ui'
import { UI_TEXTS, useI18n } from '../i18n'
import { NO_DESCRIPTION } from './overlay'

const props = withDefaults(
  defineProps<{
    title: string
    description?: string
    /** Closes only by its own actions, so what it shows once is not lost to Escape or to a press beside it. */
    persistent?: boolean
  }>(),
  { persistent: false },
)
const open = defineModel<boolean>('open', { default: false })
const { t } = useI18n(UI_TEXTS)

function hold(event: Event) {
  if (props.persistent) event.preventDefault()
}
</script>

<template>
  <DialogRoot v-model:open="open">
    <DialogTrigger v-if="$slots.trigger" as-child><slot name="trigger" /></DialogTrigger>
    <DialogPortal>
      <DialogOverlay class="overlay" />
      <DialogContent
        class="sheet dialog"
        v-bind="description ? {} : NO_DESCRIPTION"
        @escape-key-down="hold"
        @interact-outside="hold"
      >
        <header class="dialog__header">
          <DialogTitle class="dialog__title">{{ title }}</DialogTitle>
          <DialogClose v-if="!persistent" class="dialog__close" :aria-label="t('dialog.close')">
            <X :size="20" aria-hidden="true" />
          </DialogClose>
        </header>
        <DialogDescription v-if="description" class="dialog__description">{{ description }}</DialogDescription>
        <div class="dialog__body"><slot /></div>
        <footer v-if="$slots.actions" class="sheet__actions"><slot name="actions" /></footer>
      </DialogContent>
    </DialogPortal>
  </DialogRoot>
</template>

<style scoped src="./overlay.css"></style>

<style scoped>
.dialog__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
}

.dialog__title {
  font-size: var(--text-lg);
}

.dialog__close {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  margin: calc(-1 * var(--space-2));
  background: transparent;
  border: 0;
  border-radius: var(--radius-sm);
  color: var(--color-text-muted);
}

.dialog__close:hover {
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.dialog__description {
  color: var(--color-text-muted);
}

.dialog__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}
</style>
