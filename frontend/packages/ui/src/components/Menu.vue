<script lang="ts">
export interface MenuItem {
  readonly label: string
  readonly select: () => void
  readonly danger?: boolean
  readonly disabled?: boolean
}
</script>

<script setup lang="ts">
import { Ellipsis } from '@lucide/vue'
import { DropdownMenuContent, DropdownMenuItem, DropdownMenuPortal, DropdownMenuRoot, DropdownMenuTrigger } from 'reka-ui'
import { useTemplateRef } from 'vue'

defineProps<{
  /** The accessible name of the trigger, which names what the menu acts on, such as "Actions for sp.example.com". */
  label: string
  items: readonly MenuItem[]
}>()
const open = defineModel<boolean>('open', { default: false })
const trigger = useTemplateRef<InstanceType<typeof DropdownMenuTrigger>>('trigger')

/*
 * An item runs once the menu has closed and the focus is back on its button. A dialog that the item opens then gives the focus back
 * to the button, not to the item that is gone.
 */
let chosen: MenuItem | null = null

function closed(event: Event) {
  const item = chosen
  chosen = null
  if (item === null) return
  event.preventDefault()
  const button: HTMLElement | undefined = trigger.value?.$el
  button?.focus()
  item.select()
}
</script>

<template>
  <DropdownMenuRoot v-model:open="open" :modal="false">
    <DropdownMenuTrigger ref="trigger" class="menu__trigger" :aria-label="label">
      <Ellipsis :size="20" aria-hidden="true" />
    </DropdownMenuTrigger>
    <DropdownMenuPortal>
      <DropdownMenuContent class="menu" align="end" :side-offset="4" loop @close-auto-focus="closed">
        <DropdownMenuItem
          v-for="item in items"
          :key="item.label"
          class="menu__item"
          :class="{ 'menu__item--danger': item.danger }"
          :disabled="item.disabled"
          @select="chosen = item"
        >
          {{ item.label }}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenuPortal>
  </DropdownMenuRoot>
</template>

<style scoped>
.menu__trigger {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: var(--target-min);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  color: var(--color-text-muted);
}

.menu__trigger:hover,
.menu__trigger[data-state='open'] {
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.menu {
  z-index: 30;
  display: flex;
  flex-direction: column;
  min-width: 12rem;
  padding: var(--space-1);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  box-shadow: var(--shadow-lg);
}

.menu__item {
  display: flex;
  align-items: center;
  min-height: var(--target-min);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  color: var(--color-text);
  cursor: pointer;
  outline: none;
  user-select: none;
}

.menu__item[data-highlighted] {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
}

.menu__item--danger {
  color: var(--color-danger);
}

.menu__item--danger[data-highlighted] {
  background: var(--color-danger-soft);
  color: var(--color-danger);
}

.menu__item[data-disabled] {
  color: var(--color-text-subtle);
  cursor: default;
}
</style>
