<script setup lang="ts">
import { X } from '@lucide/vue'
import { DialogClose, DialogContent, DialogOverlay, DialogPortal, DialogRoot, DialogTitle, DialogTrigger } from 'reka-ui'
import { UI_TEXTS, useI18n } from '../i18n'
import { NO_DESCRIPTION } from './overlay'

/** A panel that slides in from the start side, for the navigation of a narrow screen. On a phone it takes the whole screen. */
defineProps<{ title: string }>()
const open = defineModel<boolean>('open', { default: false })
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <DialogRoot v-model:open="open">
    <DialogTrigger v-if="$slots.trigger" as-child><slot name="trigger" /></DialogTrigger>
    <DialogPortal>
      <DialogOverlay class="overlay drawer-overlay" />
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

<style scoped src="./overlay.css"></style>

<style scoped>
/*
 * Safari on iOS 26 paints the strip behind its toolbar in the colour of the fixed element that covers the bottom of the screen, and
 * keeps the first one it finds. So on a phone the panel covers it from the start, without an overlay or a slide before it.
 */
.drawer-overlay {
  display: none;
}

.drawer {
  position: fixed;
  inset-block: 0;
  inset-inline-start: 0;
  z-index: var(--z-dialog);
  display: flex;
  flex-direction: column;
  width: 100%;
  background: var(--color-surface);
}

@media (min-width: 640px) {
  .drawer-overlay {
    display: block;
  }

  .drawer {
    width: 20rem;
    box-shadow: var(--shadow-lg);
  }

  .drawer[data-state='open'] {
    animation: drawer-in var(--duration) ease-out;
  }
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
