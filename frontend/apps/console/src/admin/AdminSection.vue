<script setup lang="ts">
import { Banner, Button, useI18n } from '@idp/ui'
import ProblemMessage from '../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../i18n'
import { useIsAdmin, useSessions } from '../queries'
import { useEntitlements } from './entitlements'
import HubExplanation from './hub/HubExplanation.vue'
import { useAdminStore } from './store'

defineSlots<{ default?: () => unknown }>()
const { t } = useI18n(CONSOLE_TEXTS)
const sessions = useSessions()
const isAdmin = useIsAdmin()
const entitlements = useEntitlements(isAdmin)
const store = useAdminStore()

function explained(open: boolean) {
  if (!open) store.refusal = null
}
</script>

<template>
  <div class="console-stack">
    <ProblemMessage :error="sessions.error.value" />
    <p v-if="sessions.isPending.value && !sessions.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
    <template v-else-if="isAdmin">
      <p v-if="entitlements.isPending.value && !entitlements.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <template v-else>
        <div v-if="!entitlements.data.value" class="console-stack console-screen-only" data-testid="entitlements-failed">
          <ProblemMessage :error="entitlements.error.value" />
          <Banner variant="warning">
            {{ t('admin.planUnread') }}
            <template #actions>
              <Button :loading="entitlements.isFetching.value" @click="entitlements.refetch()">{{ t('admin.readPlanAgain') }}</Button>
            </template>
          </Banner>
        </div>
        <div class="admin-page">
          <slot><RouterView /></slot>
        </div>
        <HubExplanation v-if="store.refusal" :reason="store.refusal" :open="true" @update:open="explained" />
      </template>
    </template>
    <Banner v-else-if="sessions.data.value" data-testid="admins-only">{{ t('admin.adminsOnly') }}</Banner>
  </div>
</template>

<style scoped>
.admin-page {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

@media print {
  .admin-page {
    display: block;
  }
}
</style>
