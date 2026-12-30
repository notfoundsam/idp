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
import { useSelectAfterClose } from './selectAfterClose'

/** The menu of the signed-in user: who that is, the language of the pages, then [items] such as signing out. */
defineProps<{
  /** The accessible name of the trigger, which shows only an icon. */
  label: string
  /** Who is signed in, above the language. */
  account?: string | null
  items: readonly MenuItem[]
}>()
const trigger = useTemplateRef<InstanceType<typeof DropdownMenuTrigger>>('trigger')
const { choose, closed } = useSelectAfterClose(trigger)
const i18n = injectI18n()
const { t, locale } = translator(i18n, UI_TEXTS)
const languageId = useId()

function picked(value: unknown) {
  if (isLocale(value)) setLocale(i18n, value)
}
</script>

<template>
  <DropdownMenuRoot :modal="false">
    <DropdownMenuTrigger ref="trigger" class="menu__trigger user-menu__trigger" :aria-label="label">
      <CircleUser :size="24" aria-hidden="true" />
    </DropdownMenuTrigger>
    <DropdownMenuPortal>
      <DropdownMenuContent class="menu user-menu" align="end" :side-offset="4" loop @close-auto-focus="closed">
        <template v-if="account">
          <DropdownMenuLabel class="user-menu__account">{{ account }}</DropdownMenuLabel>
          <DropdownMenuSeparator class="user-menu__separator" />
        </template>
        <DropdownMenuLabel :id="languageId" class="user-menu__label">{{ t('language.label') }}</DropdownMenuLabel>
        <DropdownMenuRadioGroup :model-value="locale" :aria-labelledby="languageId" @update:model-value="picked">
          <DropdownMenuRadioItem v-for="it in LOCALES" :key="it" :value="it" :lang="it" class="menu__item">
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
          class="menu__item"
          :class="{ 'menu__item--danger': item.danger }"
          :disabled="item.disabled"
          @select="choose(item)"
        >
          <span class="user-menu__check" />
          {{ item.label }}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenuPortal>
  </DropdownMenuRoot>
</template>

<style scoped src="./menu.css"></style>

<style scoped>
.user-menu__trigger {
  border-radius: var(--radius-full);
}

:deep(.user-menu) {
  min-width: 13rem;
}

.user-menu__account {
  max-width: 18rem;
  padding: var(--space-2) var(--space-3);
  font-size: var(--text-sm);
  overflow-wrap: anywhere;
}

.user-menu__label {
  padding: var(--space-2) var(--space-3) var(--space-1);
  color: var(--color-text-muted);
  font-size: var(--text-xs);
  font-weight: var(--weight-bold);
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
