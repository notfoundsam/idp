<script setup lang="ts">
import { useI18n } from '@idp/ui'
import { AppWindow, FileKey, KeyRound, Layers, MonitorSmartphone, ScrollText, ShieldCheck, Users } from '@lucide/vue'
import { useId, type Component } from 'vue'
import { useRoute } from 'vue-router'
import { CONSOLE_TEXTS } from './i18n'

defineProps<{ admin: boolean }>()
const emit = defineEmits<{ navigated: [] }>()

interface Item {
  readonly name: string
  readonly label:
    | 'nav.security'
    | 'nav.sessions'
    | 'nav.users'
    | 'nav.serviceProviders'
    | 'nav.signingKeys'
    | 'nav.policy'
    | 'nav.audit'
    | 'nav.plan'
  readonly icon: Component
  /** The pages that open from this one, such as a user from the users, so the item stays marked on them. */
  readonly within?: readonly string[]
}

const ACCOUNT: readonly Item[] = [
  { name: 'security', label: 'nav.security', icon: KeyRound },
  { name: 'sessions', label: 'nav.sessions', icon: MonitorSmartphone },
]

const ADMINISTRATION: readonly Item[] = [
  { name: 'users', label: 'nav.users', icon: Users, within: ['user'] },
  { name: 'service-providers', label: 'nav.serviceProviders', icon: AppWindow, within: ['service-provider'] },
  { name: 'signing-keys', label: 'nav.signingKeys', icon: FileKey },
  { name: 'policy', label: 'nav.policy', icon: ShieldCheck },
  { name: 'audit', label: 'nav.audit', icon: ScrollText },
  { name: 'plan', label: 'nav.plan', icon: Layers },
]

const { t } = useI18n(CONSOLE_TEXTS)
const route = useRoute()
const accountId = useId()
const administrationId = useId()

/** Also a link to the page already shown counts, so the drawer that holds the navigation closes on any pick. */
function follow(event: MouseEvent, navigate: (event: MouseEvent) => unknown) {
  emit('navigated')
  void navigate(event)
}

const current = (item: Item) => route.name === item.name || item.within?.some((it) => it === route.name) === true
</script>

<template>
  <nav class="app-nav" :aria-label="t('shell.navigation')">
    <div class="app-nav__group">
      <p :id="accountId" class="app-nav__label">{{ t('shell.myAccount') }}</p>
      <ul class="app-nav__list" :aria-labelledby="accountId">
        <li v-for="item in ACCOUNT" :key="item.name">
          <RouterLink v-slot="{ href, navigate }" :to="{ name: item.name }" custom>
            <a :href="href" class="app-nav__link" :aria-current="current(item) ? 'page' : undefined" @click="follow($event, navigate)">
              <component :is="item.icon" :size="18" aria-hidden="true" />
              {{ t(item.label) }}
            </a>
          </RouterLink>
        </li>
      </ul>
    </div>
    <div v-if="admin" class="app-nav__group" data-testid="admin-nav">
      <p :id="administrationId" class="app-nav__label">{{ t('shell.administration') }}</p>
      <ul class="app-nav__list" :aria-labelledby="administrationId">
        <li v-for="item in ADMINISTRATION" :key="item.name">
          <RouterLink v-slot="{ href, navigate }" :to="{ name: item.name }" custom>
            <a :href="href" class="app-nav__link" :aria-current="current(item) ? 'page' : undefined" @click="follow($event, navigate)">
              <component :is="item.icon" :size="18" aria-hidden="true" />
              {{ t(item.label) }}
            </a>
          </RouterLink>
        </li>
      </ul>
    </div>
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
  gap: 2px;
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

.app-nav__link:hover {
  background: var(--color-surface-muted);
  color: var(--color-text);
}

.app-nav__link[aria-current='page'] {
  background: var(--color-accent-soft);
  color: var(--color-accent-text);
}
</style>
