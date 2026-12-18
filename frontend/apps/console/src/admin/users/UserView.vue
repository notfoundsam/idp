<script setup lang="ts">
import type { Role } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, PageHeader, Section, useI18n } from '@idp/ui'
import { ArrowLeft } from '@lucide/vue'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, toRef } from 'vue'
import { useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { useDates } from '../../format'
import { CONSOLE_TEXTS } from '../../i18n'
import { type QueryKeys, useChange } from '../../queries'
import { actorOf, hasStatus, isFull, journalOf, roleOf, statusBadgeOf, statusOf, useUserCard, USERS } from '../admin'
import { ENTITLEMENTS, useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import { noticeText, useAdminStore, type AdminNotice } from '../store'

const props = defineProps<{ id: string }>()
const dateOf = useDates()
const { t } = useI18n(CONSOLE_TEXTS)

const { admin } = useConsole()
const router = useRouter()
const store = useAdminStore()
const queries = useQueryClient()
const entitlements = useEntitlements()
const managesUsers = useFeature('CONSOLE_USERS')
const full = computed(() => entitlements.data.value !== undefined && isFull(entitlements.data.value))
const card = useUserCard(toRef(props, 'id'))
const notice = ref(store.take())

/** Two roles: an admin can only be made a user, and a user an admin, which only a plan with `CONSOLE_USERS` does. */
const otherRole = computed<Role>(() => (card.data.value?.role === 'TENANT_ADMIN' ? 'USER' : 'TENANT_ADMIN'))

/** A change tells what it did and reads the card anew, its status and journal included. */
function change(run: (id: string) => Promise<unknown>, done: AdminNotice, stale: QueryKeys = [USERS]) {
  return useChange(() => run(props.id), stale, () => {
    notice.value = done
  })
}

const resend = change((id) => admin.resendInvitation(id), { key: 'notice.resent' })
const changeRole = change((id) => admin.changeRole(id, otherRole.value), { key: 'notice.roleChanged' })
const block = change((id) => admin.blockUser(id), { key: 'notice.blocked' }, [USERS, ENTITLEMENTS])
const unblock = change((id) => admin.unblockUser(id), { key: 'notice.unblocked' }, [USERS, ENTITLEMENTS])
const endSessions = change((id) => admin.endUserSessions(id), { key: 'notice.userSessionsEnded' })
const resetMfa = change((id) => admin.resetMfa(id), { key: 'notice.mfaReset' })
/** The card leaves the cache, so going back to it shows that the user is gone rather than what they were. */
const erase = useChange(() => admin.eraseUser(props.id), [ENTITLEMENTS], async () => {
  store.notice = { key: 'notice.erased', name: card.data.value?.email ?? props.id }
  await router.push({ name: 'users' })
  queries.removeQueries({ queryKey: [...USERS, props.id] })
})

function act(action: { mutate: (variables: undefined) => void }) {
  notice.value = null
  action.mutate(undefined)
}

function confirmed(action: { mutateAsync: (variables: undefined) => Promise<unknown> }) {
  notice.value = null
  return action.mutateAsync(undefined)
}
</script>

<template>
  <RouterLink class="user-back" :to="{ name: 'users' }">
    <ArrowLeft :size="16" aria-hidden="true" />
    {{ t('user.back') }}
  </RouterLink>
  <p v-if="card.isPending.value && !card.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
  <Banner v-if="hasStatus(card.error.value, 404)" variant="danger" data-testid="no-such-user">{{ t('user.missing') }}</Banner>
  <ProblemMessage v-else :error="card.error.value" />
  <template v-if="card.data.value">
    <PageHeader :title="card.data.value.email" class="user-header" data-testid="user-email" />
    <div class="console-stack">
      <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>

      <Section :title="t('user.profile')">
        <dl class="user-profile">
          <div class="user-profile__item">
            <dt>{{ t('user.name') }}</dt>
            <dd>{{ card.data.value.name ?? t('user.noName') }}</dd>
          </div>
          <div class="user-profile__item">
            <dt>{{ t('user.role') }}</dt>
            <dd data-testid="user-role">{{ roleOf(t, card.data.value.role) }}</dd>
          </div>
          <div class="user-profile__item">
            <dt>{{ t('user.status') }}</dt>
            <dd data-testid="user-status">
              <Badge :variant="statusBadgeOf(card.data.value.status)">{{ statusOf(t, card.data.value.status) }}</Badge>
            </dd>
          </div>
        </dl>
      </Section>

      <Section :title="t('user.role')" :description="t('user.roleDescription')">
        <form
          v-if="card.data.value.role === 'TENANT_ADMIN' || managesUsers"
          class="console-form"
          data-testid="role-form"
          @submit.prevent="act(changeRole)"
        >
          <ProblemMessage :error="changeRole.error.value" :rejected="t('refused.lastAdmin')" />
          <div class="console-actions">
            <Button type="submit" :loading="changeRole.isPending.value">
              {{ card.data.value.role === 'TENANT_ADMIN' ? t('user.demote') : t('user.promote') }}
            </Button>
          </div>
        </form>
        <div v-else-if="entitlements.data.value" class="console-actions">
          <HubAction :label="t('user.promote')" reason="CONSOLE_USERS" />
        </div>
        <p v-if="entitlements.data.value && !managesUsers" class="console-muted" data-testid="demotion-note">{{ t('hub.note.demotion') }}</p>
      </Section>

      <Section v-if="card.data.value.status === 'INVITED'" :title="t('user.invitation')" :description="t('user.invitationDescription')">
        <ProblemMessage :error="resend.error.value" :rejected="t('refused.alreadyAccepted')" />
        <div class="console-actions">
          <Button :loading="resend.isPending.value" @click="act(resend)">{{ t('user.resend') }}</Button>
        </div>
      </Section>

      <Section :title="t('nav.sessions')" :description="t('user.sessionsDescription')">
        <ProblemMessage :error="endSessions.error.value" />
        <div class="console-actions">
          <Button :loading="endSessions.isPending.value" @click="act(endSessions)">{{ t('user.endSessions') }}</Button>
        </div>
      </Section>

      <Section :title="t('user.factors')" :description="t('user.factorsDescription')">
        <div class="console-actions">
          <ConfirmDialog
            :title="t('user.resetMfaTitle', { email: card.data.value.email })"
            :confirm-label="t('user.resetMfaConfirm')"
            :action="() => confirmed(resetMfa)"
            danger
          >
            <template #trigger>
              <Button>{{ t('user.resetMfa') }}</Button>
            </template>
            <p>{{ t('user.resetMfaConsequence', { email: card.data.value.email }) }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" />
            </template>
          </ConfirmDialog>
        </div>
      </Section>

      <Section :title="t('nav.serviceProviders')">
        <ul v-if="card.data.value.serviceProviders.length > 0" class="user-list">
          <li v-for="provider in card.data.value.serviceProviders" :key="provider.id" class="user-list__item" data-testid="service-provider">
            <RouterLink :to="{ name: 'service-provider', params: { id: provider.id } }">{{ provider.name }}</RouterLink>
            <small class="console-muted user-list__detail">{{ provider.entityId }}</small>
          </li>
        </ul>
        <p v-else class="console-muted" data-testid="no-service-providers">{{ t('user.noServices') }}</p>
      </Section>

      <Section :title="t('user.events')">
        <ol v-if="card.data.value.events.length > 0" class="user-list">
          <li v-for="event in card.data.value.events" :key="event.id" class="user-list__item" data-testid="user-event">
            <span class="console-muted user-list__detail">{{ dateOf(event.occurredAt) }}</span>
            <span><code>{{ event.action }}</code> {{ t('user.eventBy', { actor: actorOf(t, event, card.data.value.id) }) }}</span>
          </li>
        </ol>
        <p v-else class="console-muted">{{ t('user.noEvents') }}</p>
        <RouterLink :to="journalOf({ type: 'USER', id: card.data.value.id })" data-testid="user-journal">{{ t('user.journal') }}</RouterLink>
      </Section>

      <Section :title="t('page.dangerZone')" class="danger-zone">
        <div v-if="card.data.value.status === 'ACTIVE'" class="danger-row">
          <p class="console-muted">{{ t('user.blockDescription') }}</p>
          <ConfirmDialog
            :title="t('user.blockTitle', { email: card.data.value.email })"
            :confirm-label="t('user.blockConfirm')"
            :action="() => confirmed(block)"
            danger
          >
            <template #trigger>
              <Button variant="danger">{{ t('user.block') }}</Button>
            </template>
            <p>{{ t('user.blockConsequence') }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" :rejected="t('refused.block')" />
            </template>
          </ConfirmDialog>
        </div>
        <div v-if="card.data.value.status === 'BLOCKED'" class="danger-row">
          <p class="console-muted">{{ t('user.unblockDescription') }}</p>
          <HubAction v-if="full" :label="t('user.unblock')" reason="user-limit" />
          <Button v-else :loading="unblock.isPending.value" @click="act(unblock)">{{ t('user.unblock') }}</Button>
        </div>
        <ProblemMessage :error="unblock.error.value" :rejected="t('refused.unblock')" />
        <div class="danger-row">
          <p class="console-muted">{{ t('user.eraseDescription') }}</p>
          <ConfirmDialog
            :title="t('user.eraseTitle', { email: card.data.value.email })"
            :confirm-label="t('user.eraseConfirm')"
            :action="() => confirmed(erase)"
            danger
          >
            <template #trigger>
              <Button variant="danger">{{ t('user.erase') }}</Button>
            </template>
            <p>{{ t('user.eraseDescription') }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" :rejected="t('refused.lastAdmin')" />
            </template>
          </ConfirmDialog>
        </div>
      </Section>
    </div>
  </template>
</template>

<style scoped>
.user-back {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  min-height: var(--target-min);
  margin-bottom: var(--space-2);
}

.user-header :deep(h1) {
  overflow-wrap: anywhere;
}

.user-profile {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.user-profile__item {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.user-profile__item dt {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.user-profile__item dd {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.user-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: 0;
  list-style: none;
}

.user-list__item {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
  overflow-wrap: anywhere;
}

.user-list__detail {
  font-size: var(--text-sm);
}

.danger-zone {
  border-color: var(--color-danger-border);
}

.danger-row {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}

.danger-row + .danger-row {
  padding-top: var(--space-3);
  border-top: 1px solid var(--color-border);
}

@media (min-width: 640px) {
  .user-profile__item {
    display: grid;
    grid-template-columns: minmax(8rem, 1fr) 3fr;
    gap: var(--space-4);
  }

  .user-list__item {
    flex-direction: row;
    flex-wrap: wrap;
    align-items: baseline;
    gap: var(--space-1) var(--space-3);
  }

  .danger-row {
    flex-direction: row;
    align-items: center;
    justify-content: space-between;
    gap: var(--space-4);
  }

  .danger-row > :deep(button) {
    flex: none;
  }
}
</style>
