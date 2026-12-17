<script setup lang="ts">
import { X } from '@lucide/vue'
import { DialogClose, DialogContent, DialogOverlay, DialogPortal, DialogRoot, DialogTitle, DialogTrigger } from 'reka-ui'
import { UI_TEXTS, useI18n } from '../i18n'

/** A panel that slides in from the start side, for the navigation of a narrow screen. */
defineProps<{ title: string }>()
const open = defineModel<boolean>('open', { default: false })
const { t } = useI18n(UI_TEXTS)
const NO_DESCRIPTION = { 'aria-describedby': undefined }
</script>

<template>
  <DialogRoot v-model:open="open">
    <DialogTrigger v-if="$slots.trigger" as-child><slot name="trigger" /></DialogTrigger>
    <DialogPortal>
      <DialogOverlay class="drawer-overlay" />
      <DialogContent class="drawer" v-bind="NO_DESCRIPTION">
        <header class="drawer__header">
          <DialogTitle class="drawer__title">{{ title }}</DialogTitle>
          <DialogClose class="drawer__close" :aria-label="t('dialog.close')">
            <X :size="20" aria-hidden="true" />
          </DialogClose>
        </header>
        <div class="drawer__body"><slot /></div>
      </DialogContent>
    </DialogPortal>
  </DialogRoot>
</template>

<style scoped>
.drawer-overlay {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: rgb(15 23 42 / 0.5);
}

.drawer {
  position: fixed;
  inset-block: 0;
  inset-inline-start: 0;
  z-index: 50;
  display: flex;
  flex-direction: column;
  width: min(20rem, calc(100vw - var(--space-12)));
  background: var(--color-surface);
  box-shadow: var(--shadow-lg);
}

.drawer[data-state='open'] {
  animation: drawer-in var(--duration) ease-out;
}

.drawer__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-2) var(--space-2) var(--space-2) var(--space-4);
  border-bottom: 1px solid var(--color-border);
}

.drawer__title {
  font-size: var(--text-base);
}

.drawer__close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: transparent;
  border: 0;
  border-radius: var(--radius-sm);
  color: var(--color-text-muted);
}

.drawer__close:hover {
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.drawer__body {
  flex: 1;
  padding: var(--space-4);
  overflow-y: auto;
}

@keyframes drawer-in {
  from {
    transform: translateX(-100%);
  }
}
</style>
