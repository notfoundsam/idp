<script setup lang="ts">
import { useI18n } from '@idp/ui'
import { AppWindow, FolderSync, House, KeyRound, Layers, MonitorSmartphone, ScrollText, ShieldCheck, Users, UsersRound } from '@lucide/vue'
import { computed, useId, type Component } from 'vue'
import { useRoute } from 'vue-router'
import { CONSOLE_TEXTS, type ConsoleTexts } from './i18n'

const props = defineProps<{ admin: boolean }>()
const emit = defineEmits<{ navigated: [] }>()

interface Item {
  readonly name: string
  readonly label: Extract<keyof ConsoleTexts, `nav.${string}`>
  readonly icon: Component
  /** The pages that open from this one, such as a user from the users, so the item stays marked on them. */
  readonly within?: readonly string[]
}

interface Group {
  readonly label: 'shell.myAccount' | 'shell.administration'
  readonly admin: boolean
  readonly items: readonly Item[]
}

/** What an admin comes for stands first. */
const GROUPS: readonly Group[] = [
  {
    label: 'shell.administration',
    admin: true,
    items: [
      { name: 'home', label: 'nav.overview', icon: House },
      { name: 'users', label: 'nav.users', icon: Users, within: ['user', 'import'] },
      { name: 'groups', label: 'nav.groups', icon: UsersRound, within: ['group'] },
      { name: 'directory', label: 'nav.directory', icon: FolderSync },
      { name: 'service-providers', label: 'nav.serviceProviders', icon: AppWindow, within: ['service-provider', 'provisioning', 'signing-keys'] },
      { name: 'policy', label: 'nav.policy', icon: ShieldCheck },
      { name: 'audit', label: 'nav.audit', icon: ScrollText },
      { name: 'plan', label: 'nav.plan', icon: Layers },
    ],
  },
  {
    label: 'shell.myAccount',
    admin: false,
    items: [
      { name: 'security', label: 'nav.security', icon: KeyRound },
      { name: 'sessions', label: 'nav.sessions', icon: MonitorSmartphone },
    ],
  },
]

const { t } = useI18n(CONSOLE_TEXTS)
const route = useRoute()
const groupId = useId()

/** Also a link to the page already shown counts, so the drawer that holds the navigation closes on any pick. */
function follow(event: MouseEvent, navigate: (event: MouseEvent) => unknown) {
  emit('navigated')
  void navigate(event)
}

/** The first page of a user who is no admin is that of their sign-in methods. */
const shown = computed(() => (route.name === 'home' && !props.admin ? 'security' : route.name))
const current = (item: Item) => shown.value === item.name || item.within?.some((it) => it === shown.value) === true
</script>

<template>
  <nav class="app-nav" :aria-label="t('shell.navigation')">
    <template v-for="(group, index) in GROUPS" :key="group.label">
      <div v-if="!group.admin || admin" class="app-nav__group" :data-testid="group.admin ? 'admin-nav' : undefined">
        <p :id="`${groupId}-${index}`" class="app-nav__label">{{ t(group.label) }}</p>
        <ul class="app-nav__list" :aria-labelledby="`${groupId}-${index}`">
          <li v-for="item in group.items" :key="item.name">
            <RouterLink v-slot="{ href, navigate }" :to="{ name: item.name }" custom>
              <a :href="href" class="app-nav__link" :aria-current="current(item) ? 'page' : undefined" @click="follow($event, navigate)">
                <component :is="item.icon" :size="18" class="app-nav__icon" aria-hidden="true" />
                {{ t(item.label) }}
              </a>
            </RouterLink>
          </li>
        </ul>
      </div>
    </template>
  </nav>
</template>

<style scoped>
.app-nav {
  display: flex;
  flex-direction: column;
  gap: var(--space-6);
}

.app-nav__group {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.app-nav__label {
  padding: 0 var(--space-3);
  color: var(--color-text-subtle);
  font-size: var(--text-xs);
  font-weight: var(--weight-bold);
  letter-spacing: 0.04em;
  text-transform: uppercase;
}

.app-nav__list {
  display: flex;
  flex-direction: column;
  gap: var(--space-0-5);
  padding: 0;
  list-style: none;
}

.app-nav__link {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  min-height: var(--target-min);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  color: var(--color-text-muted);
  font-weight: var(--weight-medium);
  text-decoration: none;
}

.app-nav__icon {
  flex: none;
}

.app-nav__link:hover {
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.app-nav__link[aria-current='page'] {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
}
</style>
