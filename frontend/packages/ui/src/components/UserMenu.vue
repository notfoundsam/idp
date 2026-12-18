<script setup lang="ts">
import { Check, CircleUser } from '@lucide/vue'
import {
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuItemIndicator,
  DropdownMenuLabel,
  DropdownMenuPortal,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuRoot,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from 'reka-ui'
import { useId, useTemplateRef } from 'vue'
import { injectI18n, isLocale, LANGUAGE_NAMES, LOCALES, setLocale, translator, UI_TEXTS } from '../i18n'
import type { MenuItem } from './Menu.vue'

/** The menu of the signed-in user: the language of the pages, then [items] such as signing out. */
defineProps<{
  /** The accessible name of the trigger, which shows only an icon. */
  label: string
  items: readonly MenuItem[]
}>()
const open = defineModel<boolean>('open', { default: false })
const trigger = useTemplateRef<InstanceType<typeof DropdownMenuTrigger>>('trigger')
const i18n = injectI18n()
const { t, locale } = translator(i18n, UI_TEXTS)
const languageId = useId()

function picked(value: unknown) {
  if (isLocale(value)) setLocale(i18n, value)
}

/* An item runs once the menu has closed and the focus is back on its button, as in the menu of a row. */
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
    <DropdownMenuTrigger ref="trigger" class="user-menu__trigger" :aria-label="label">
      <CircleUser :size="24" aria-hidden="true" />
    </DropdownMenuTrigger>
    <DropdownMenuPortal>
      <DropdownMenuContent class="user-menu" align="end" :side-offset="4" loop @close-auto-focus="closed">
        <DropdownMenuLabel :id="languageId" class="user-menu__label">{{ t('language.label') }}</DropdownMenuLabel>
        <DropdownMenuRadioGroup :model-value="locale" :aria-labelledby="languageId" @update:model-value="picked">
          <DropdownMenuRadioItem v-for="it in LOCALES" :key="it" :value="it" :lang="it" class="user-menu__item">
            <span class="user-menu__check">
              <DropdownMenuItemIndicator><Check :size="16" aria-hidden="true" /></DropdownMenuItemIndicator>
            </span>
            {{ LANGUAGE_NAMES[it] }}
          </DropdownMenuRadioItem>
        </DropdownMenuRadioGroup>
        <DropdownMenuSeparator class="user-menu__separator" />
        <DropdownMenuItem
          v-for="item in items"
          :key="item.label"
          class="user-menu__item"
          :class="{ 'user-menu__item--danger': item.danger }"
          :disabled="item.disabled"
          @select="chosen = item"
        >
          <span class="user-menu__check" />
          {{ item.label }}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenuPortal>
  </DropdownMenuRoot>
</template>

<style scoped>
.user-menu__trigger {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: var(--target-min);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--radius-full);
  color: var(--color-text-muted);
}

.user-menu__trigger:hover,
.user-menu__trigger[data-state='open'] {
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.user-menu {
  z-index: 30;
  display: flex;
  flex-direction: column;
  min-width: 13rem;
  padding: var(--space-1);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  box-shadow: var(--shadow-lg);
}

.user-menu__label {
  padding: var(--space-2) var(--space-3) var(--space-1);
  color: var(--color-text-muted);
  font-size: var(--text-xs);
  font-weight: var(--weight-bold);
}

.user-menu__item {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--target-min);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  color: var(--color-text);
  cursor: pointer;
  outline: none;
  user-select: none;
}

.user-menu__item[data-highlighted] {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
}

.user-menu__item--danger {
  color: var(--color-danger);
}

.user-menu__item--danger[data-highlighted] {
  background: var(--color-danger-soft);
  color: var(--color-danger);
}

.user-menu__item[data-disabled] {
  color: var(--color-text-subtle);
  cursor: default;
}

.user-menu__check {
  display: inline-flex;
  flex: none;
  width: 16px;
}

.user-menu__separator {
  height: 1px;
  margin: var(--space-1) 0;
  background: var(--color-border);
}
</style>
