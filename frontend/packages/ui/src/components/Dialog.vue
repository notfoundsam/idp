<script setup lang="ts">
import { X } from '@lucide/vue'
import { DialogClose, DialogContent, DialogDescription, DialogOverlay, DialogPortal, DialogRoot, DialogTitle, DialogTrigger } from 'reka-ui'
import { UI_TEXTS, useI18n } from '../i18n'

defineProps<{ title: string; description?: string }>()
const open = defineModel<boolean>('open', { default: false })
const { t } = useI18n(UI_TEXTS)
// Reka points aria-describedby at a description that is not there, and warns, unless told that there is none.
const NO_DESCRIPTION = { 'aria-describedby': undefined }
</script>

<template>
  <DialogRoot v-model:open="open">
    <DialogTrigger v-if="$slots.trigger" as-child><slot name="trigger" /></DialogTrigger>
    <DialogPortal>
      <DialogOverlay class="dialog-overlay" />
      <DialogContent class="dialog" v-bind="description ? {} : NO_DESCRIPTION">
        <header class="dialog__header">
          <DialogTitle class="dialog__title">{{ title }}</DialogTitle>
          <DialogClose class="dialog__close" :aria-label="t('dialog.close')">
            <X :size="20" aria-hidden="true" />
          </DialogClose>
        </header>
        <DialogDescription v-if="description" class="dialog__description">{{ description }}</DialogDescription>
        <div class="dialog__body"><slot /></div>
        <footer v-if="$slots.actions" class="dialog__actions"><slot name="actions" /></footer>
      </DialogContent>
    </DialogPortal>
  </DialogRoot>
</template>

<style scoped>
.dialog-overlay {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: rgb(15 23 42 / 0.5);
}

.dialog {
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

.dialog__actions {
  display: flex;
  flex-direction: column-reverse;
  gap: var(--space-2);
}

@media (min-width: 640px) {
  .dialog {
    inset: 50% auto auto 50%;
    width: min(32rem, calc(100vw - 2 * var(--space-6)));
    padding: var(--space-6);
    border-radius: var(--radius-lg);
    transform: translate(-50%, -50%);
  }

  .dialog__actions {
    flex-direction: row;
    justify-content: flex-end;
  }
}
</style>
