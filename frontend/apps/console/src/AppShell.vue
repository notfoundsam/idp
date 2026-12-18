<script setup lang="ts">
import { Drawer, Logo, useI18n, useMediaQuery, UserMenu, type MenuItem } from '@idp/ui'
import { Menu } from '@lucide/vue'
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import AppNavigation from './AppNavigation.vue'
import { CONSOLE_TEXTS } from './i18n'

const props = defineProps<{
  host: string
  /** Null until the account is read, and when it cannot be. */
  email: string | null
  admin: boolean
  signingOut: boolean
}>()
const emit = defineEmits<{ signOut: [] }>()
defineSlots<{
  default: () => unknown
  /** The plan of the organisation, for its admins. */
  plan?: () => unknown
}>()

/** From this width the navigation stays beside the page; below it, a drawer holds it. The breakpoint of `tokens.css`. */
const SIDEBAR = '(min-width: 1024px)'

const { t } = useI18n(CONSOLE_TEXTS)
const route = useRoute()
const wide = useMediaQuery(SIDEBAR)
const drawer = ref(false)

watch(() => route.fullPath, () => (drawer.value = false))
watch(wide, () => (drawer.value = false))

const userItems = computed<MenuItem[]>(() => [{ label: t('shell.signOut'), select: () => emit('signOut'), disabled: props.signingOut }])
</script>

<template>
  <div class="app-shell" :class="{ 'app-shell--wide': wide }">
    <header class="app-bar">
      <Drawer v-if="!wide" v-model:open="drawer" :title="t('shell.navigation')">
        <template #trigger>
          <button type="button" class="app-bar__menu" :aria-label="t('shell.openNavigation')">
            <Menu :size="24" aria-hidden="true" />
          </button>
        </template>
        <AppNavigation :admin="admin" @navigated="drawer = false" />
      </Drawer>
      <div class="app-bar__brand">
        <Logo :size="28" />
        <span class="app-bar__host" data-testid="console-host">{{ host }}</span>
      </div>
      <div class="app-bar__end">
        <slot name="plan" />
        <span v-if="email" class="app-bar__email" data-testid="account-email">{{ email }}</span>
        <UserMenu :label="t('shell.accountMenu')" :items="userItems" />
      </div>
    </header>
    <aside v-if="wide" class="app-sidebar">
      <AppNavigation :admin="admin" />
    </aside>
    <main class="app-main">
      <div class="app-main__content">
        <slot />
      </div>
    </main>
  </div>
</template>

<style scoped>
.app-shell {
  display: grid;
  grid-template-rows: auto 1fr;
  grid-template-columns: minmax(0, 1fr);
  grid-template-areas:
    'bar'
    'main';
  min-height: 100vh;
  min-height: 100dvh;
}

.app-shell--wide {
  grid-template-columns: 240px minmax(0, 1fr);
  grid-template-areas:
    'bar bar'
    'sidebar main';
}

.app-bar {
  position: sticky;
  top: 0;
  z-index: 20;
  grid-area: bar;
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: 56px;
  padding: var(--space-1) var(--space-2) var(--space-1) var(--space-2);
  background: var(--color-surface);
  border-bottom: 1px solid var(--color-border);
}

.app-bar__menu {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  min-width: var(--target-min);
  background: transparent;
  border: 0;
  border-radius: var(--radius-sm);
  color: var(--color-text);
}

.app-bar__menu:hover {
  background: var(--color-surface-muted);
}

.app-bar__brand {
  display: flex;
  flex: 0 1 auto;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
}

.app-bar__brand :deep(svg) {
  flex: none;
}

.app-bar__host {
  overflow: hidden;
  font-weight: var(--weight-bold);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-bar__end {
  display: flex;
  flex: 1 1 0;
  align-items: center;
  justify-content: flex-end;
  gap: var(--space-2);
  min-width: 0;
}

.app-bar__email {
  overflow: hidden;
  color: var(--color-text-muted);
  font-size: var(--text-sm);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-sidebar {
  position: sticky;
  top: 57px;
  grid-area: sidebar;
  align-self: start;
  height: calc(100dvh - 57px);
  padding: var(--space-6) var(--space-3);
  overflow-y: auto;
  background: var(--color-surface);
  border-right: 1px solid var(--color-border);
}

.app-main {
  grid-area: main;
  min-width: 0;
  padding: var(--space-6) var(--space-4) var(--space-12);
}

.app-main__content {
  max-width: 960px;
  margin: 0 auto;
}

@media (min-width: 640px) {
  .app-bar {
    padding: var(--space-1) var(--space-4);
  }

  .app-main {
    padding: var(--space-8) var(--space-6) var(--space-12);
  }
}

@media (min-width: 1024px) {
  .app-main {
    padding: var(--space-8) var(--space-10) var(--space-12);
  }
}
</style>

<style>
/* Not scoped: the pages inside the shell lay out their sections and forms with these. */
.console-stack {
  display: flex;
  flex-direction: column;
  gap: var(--space-6);
}

.console-form {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: var(--space-4);
}

.console-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.console-muted {
  color: var(--color-text-muted);
}
</style>
