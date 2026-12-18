<script setup lang="ts">
import { Badge, useI18n } from '@idp/ui'
import { computed } from 'vue'
import { useEntitlements } from './admin/entitlements'
import AppShell from './AppShell.vue'
import { useConsole } from './context'
import { CONSOLE_TEXTS } from './i18n'
import { useLogout } from './logout'
import { useIsAdmin, useSessions } from './queries'

const { browser } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const sessions = useSessions()
const isAdmin = useIsAdmin()
const entitlements = useEntitlements(isAdmin)
const plan = computed(() => (isAdmin.value ? entitlements.data.value?.plan : undefined))
const { logout, busy } = useLogout()
</script>

<template>
  <AppShell :host="browser.host" :email="sessions.data.value?.email ?? null" :admin="isAdmin" :signing-out="busy" @sign-out="logout">
    <template v-if="plan" #plan>
      <RouterLink :to="{ name: 'plan' }" class="plan-badge" data-testid="plan-badge" :aria-label="t('shell.plan', { plan: t(`plan.${plan}` as const) })">
        <Badge :variant="plan === 'HUB' ? 'hub' : 'neutral'">{{ t(`plan.${plan}` as const) }}</Badge>
      </RouterLink>
    </template>
    <RouterView />
  </AppShell>
</template>

<style scoped>
.plan-badge {
  display: inline-flex;
  flex: none;
  align-items: center;
  min-height: var(--target-min);
  border-radius: var(--radius-sm);
  text-decoration: none;
}
</style>
