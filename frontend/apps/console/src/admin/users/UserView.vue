<script setup lang="ts">
import { loginOf, type Role, type UserCard } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DescriptionList, PageHeader, Section, useI18n } from '@idp/ui'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, nextTick, ref, toRef, useTemplateRef } from 'vue'
import { useRouter } from 'vue-router'
import BackLink from '../../components/BackLink.vue'
import DangerRow from '../../components/DangerRow.vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { type QueryKeys, useChange } from '../../queries'
import {
  actionOf,
  actorOf,
  hasStatus,
  isFull,
  journalOf,
  roleOf,
  SHOWING_USERS,
  statusBadgeOf,
  statusOf,
  useGroups,
  USERS,
  useServiceProviders,
  useUserCard,
} from '../admin'
import { ENTITLEMENTS, useEntitlements, useFeature } from '../entitlements'
import GroupLinks from '../groups/GroupLinks.vue'
import HubAction from '../hub/HubAction.vue'
import { noticeText, useAdminStore, type AdminNotice } from '../store'
import AccessLink from './AccessLink.vue'
import UsernameSection from './UsernameSection.vue'

const props = defineProps<{ id: string }>()
const { t, d } = useI18n(CONSOLE_TEXTS)

const { admin } = useConsole()
const router = useRouter()
const store = useAdminStore()
const queries = useQueryClient()
const entitlements = useEntitlements()
const managesUsers = useFeature('CONSOLE_USERS')
const full = computed(() => entitlements.data.value !== undefined && isFull(entitlements.data.value))
const card = useUserCard(toRef(props, 'id'))
const login = computed(() => (card.data.value ? loginOf(card.data.value) : props.id))
const lacksEmail = computed(() => card.data.value?.email === null)
const notice = ref(store.take())
const handOver = store.takeHandOver()
const header = useTemplateRef<InstanceType<typeof PageHeader>>('header')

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
const removeEmail = useChange(() => admin.removeUserEmail(props.id), SHOWING_USERS, () => {
  notice.value = { key: card.data.value?.status === 'BLOCKED' ? 'notice.emailRemovedBlocked' : 'notice.emailRemoved' }
})
/** The API refuses it otherwise. */
const keepsEmail = computed(() => {
  const user = card.data.value
  if (!user) return null
  if (user.directory !== null) return t('user.emailManaged')
  if (user.role === 'TENANT_ADMIN') return t('user.emailOfAdmin')
  return user.username === null ? t('user.emailOnly') : null
})
const erased = ref(false)
/** Nothing holds the card of a user who is gone. It leaves the cache, so going back to it shows that the user is gone rather than what they were. */
const erase = useChange(() => admin.eraseUser(props.id), [ENTITLEMENTS], async () => {
  store.notice = { key: 'notice.erased', name: login.value }
  erased.value = true
  await nextTick()
  await router.push({ name: 'users' })
  queries.removeQueries({ queryKey: [...USERS, props.id] })
})

const services = useServiceProviders()
const groups = useGroups()
/** The directory alone decides who is in a group it manages. */
const ownGroups = computed(() => (groups.data.value ?? []).filter((it) => !it.managed))

/** What a user gets into also shows on the pages of the services and of the groups. */
async function changing(run: Promise<unknown>) {
  await run
  notice.value = null
  await Promise.all(SHOWING_USERS.map((queryKey) => queries.invalidateQueries({ queryKey })))
}

function wayIn({ direct, groups }: UserCard['serviceProviders'][number]) {
  const names = groups.join(', ')
  if (groups.length === 0) return t('user.direct')
  return direct ? t('user.directAndGroups', { groups: names }) : t('user.throughGroups', { groups: names })
}

function act(action: { mutate: (variables: undefined) => void }) {
  notice.value = null
  action.mutate(undefined)
}

function confirmed(action: { mutateAsync: (variables: undefined) => Promise<unknown> }) {
  notice.value = null
  return action.mutateAsync(undefined)
}

/** The section goes with the email, and its button with it, so a keyboard or a screen reader goes on from the top. */
async function emailRemoved() {
  await confirmed(removeEmail)
  await nextTick()
  header.value?.focus()
}
</script>

<template>
  <BackLink :to="{ name: 'users' }">{{ t('user.back') }}</BackLink>
  <p v-if="card.isPending.value && !card.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
  <Banner v-if="hasStatus(card.error.value, 404)" variant="danger" data-testid="no-such-user">{{ t('user.missing') }}</Banner>
  <ProblemMessage v-else :error="card.error.value" />
  <template v-if="card.data.value">
    <PageHeader ref="header" :title="login" data-testid="user-login">
      <template v-if="card.data.value.directory" #meta>
        <Badge data-testid="managed-badge">{{ t('directory.badge') }}</Badge>
      </template>
    </PageHeader>
    <div class="console-stack">
      <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>

      <Section :title="t('user.profile')" :description="card.data.value.directory ? t('user.managed') : undefined">
        <DescriptionList>
          <div>
            <dt>{{ t('user.name') }}</dt>
            <dd>{{ card.data.value.name ?? t('user.notGiven') }}</dd>
          </div>
          <div>
            <dt>{{ t('user.email') }}</dt>
            <dd data-testid="profile-email">{{ card.data.value.email ?? t('user.notGiven') }}</dd>
          </div>
          <div>
            <dt>{{ t('user.username') }}</dt>
            <dd data-testid="profile-username">{{ card.data.value.username ?? t('user.notGiven') }}</dd>
          </div>
          <div>
            <dt>{{ t('user.role') }}</dt>
            <dd data-testid="user-role">{{ roleOf(t, card.data.value.role) }}</dd>
          </div>
          <div>
            <dt>{{ t('user.status') }}</dt>
            <dd data-testid="user-status">
              <Badge :variant="statusBadgeOf(card.data.value.status)">{{ statusOf(t, card.data.value.status) }}</Badge>
            </dd>
          </div>
        </DescriptionList>
      </Section>

      <UsernameSection :user="card.data.value" @started="notice = null" @done="(told) => (notice = told)" />

      <Section v-if="card.data.value.emailAdded" anchor="email" :title="t('user.email')" :description="t('user.emailAdded')">
        <p v-if="keepsEmail" class="console-muted" data-testid="email-stays">{{ keepsEmail }}</p>
        <div v-else class="console-actions">
          <ConfirmDialog
            :title="t('user.removeEmailTitle', { email: card.data.value.email ?? '' })"
            :confirm-label="t('user.removeEmail')"
            :action="emailRemoved"
            danger
          >
            <template #trigger>
              <Button>{{ t('user.removeEmail') }}</Button>
            </template>
            <p>{{ t('user.removeEmailConsequence', { username: card.data.value.username ?? '' }) }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" :rejected="t('refused.removeEmail')" :conflict="t('user.emailManaged')" />
            </template>
          </ConfirmDialog>
        </div>
      </Section>

      <Section anchor="role" :title="t('user.role')" :description="t('user.roleDescription')">
        <p v-if="card.data.value.role === 'USER' && lacksEmail" class="console-muted" data-testid="admin-needs-email">
          {{ t('user.adminNeedsEmail') }}
        </p>
        <form
          v-else-if="card.data.value.role === 'TENANT_ADMIN' || managesUsers"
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

      <Section
        v-if="card.data.value.status === 'INVITED' && !lacksEmail"
        anchor="invitation"
        :title="t('user.invitation')"
        :description="t('user.invitationDescription')"
      >
        <ProblemMessage :error="resend.error.value" :rejected="t('refused.alreadyAccepted')" />
        <div class="console-actions">
          <Button :loading="resend.isPending.value" @click="act(resend)">{{ t('user.resend') }}</Button>
        </div>
      </Section>

      <AccessLink v-if="!erased" :user="card.data.value" :fresh="handOver === card.data.value.id" @started="notice = null" @gone="header?.focus()" />

      <Section anchor="sessions" :title="t('nav.sessions')" :description="t('user.sessionsDescription')">
        <ProblemMessage :error="endSessions.error.value" />
        <div class="console-actions">
          <Button :loading="endSessions.isPending.value" @click="act(endSessions)">{{ t('user.endSessions') }}</Button>
        </div>
      </Section>

      <Section anchor="factors" :title="t('user.factors')" :description="t('user.factorsDescription')">
        <div class="console-actions">
          <ConfirmDialog
            :title="t('user.resetMfaTitle', { login })"
            :confirm-label="t('user.resetMfaConfirm')"
            :action="() => confirmed(resetMfa)"
            danger
          >
            <template #trigger>
              <Button>{{ t('user.resetMfa') }}</Button>
            </template>
            <p>{{ t('user.resetMfaConsequence', { login }) }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" />
            </template>
          </ConfirmDialog>
        </div>
      </Section>

      <Section anchor="services" :title="t('nav.serviceProviders')" :description="t('user.servicesDescription')">
        <p v-if="lacksEmail && card.data.value.serviceProviders.some((it) => it.needsEmail)" class="console-muted" data-testid="services-need-email">
          {{ t('user.servicesNeedEmail') }}
        </p>
        <GroupLinks
          :items="card.data.value.serviceProviders"
          :options="services.data.value ?? []"
          :pick-label="t('group.pickService')"
          :add-label="t('user.letIn')"
          :empty="t('user.noServices')"
          :to="(service) => ({ name: 'service-provider', params: { id: service } })"
          :add="(service) => changing(admin.assignUsers(service, [id]))"
          :remove="(service) => changing(admin.unassignUsers(service, [id]))"
          :removable="(service) => service.direct"
          feature="CONSOLE_USERS"
          pick-id="service-pick"
          row-test-id="service-provider"
          empty-test-id="no-service-providers"
          form-test-id="service-form"
        >
          <template #detail="{ item }">
            <small class="console-muted user-list__detail" data-testid="way-in">{{ wayIn(item) }}</small>
            <Badge v-if="lacksEmail && item.needsEmail" variant="warning" class="user-service__mark" data-testid="lacks-email">{{ t('service.lacksEmail') }}</Badge>
          </template>
        </GroupLinks>
      </Section>

      <Section anchor="groups" :title="t('nav.groups')" :description="t('user.groupsDescription')">
        <GroupLinks
          :items="card.data.value.groups"
          :options="ownGroups"
          :pick-label="t('service.pickGroup')"
          :add-label="t('user.join')"
          :empty="t('user.noGroups')"
          :to="(group) => ({ name: 'group', params: { id: group } })"
          :add="(group) => changing(admin.addGroupMembers(group, [id]))"
          :remove="(group) => changing(admin.removeGroupMembers(group, [id]))"
          :removable="(group) => ownGroups.some((it) => it.id === group.id)"
          pick-id="group-pick"
          row-test-id="group-of-user"
          empty-test-id="no-groups-of-user"
          form-test-id="group-form"
        />
      </Section>

      <Section :title="t('user.events')">
        <ol v-if="card.data.value.events.length > 0" class="user-list">
          <li v-for="event in card.data.value.events" :key="event.id" class="user-list__item" data-testid="user-event">
            <span class="console-muted user-list__detail">{{ d(event.occurredAt) }}</span>
            <span>{{ actionOf(t, event.action) }}, {{ t('user.eventBy', { actor: actorOf(t, event, card.data.value.id) }) }}</span>
          </li>
        </ol>
        <p v-else class="console-muted">{{ t('user.noEvents') }}</p>
        <RouterLink :to="journalOf({ type: 'USER', id: card.data.value.id })" data-testid="user-journal">{{ t('user.journal') }}</RouterLink>
      </Section>

      <Section anchor="danger" :title="t('page.dangerZone')" danger>
        <DangerRow v-if="card.data.value.status === 'ACTIVE'" :description="t('user.blockDescription')">
          <ConfirmDialog
            :title="t('user.blockTitle', { login })"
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
        </DangerRow>
        <p v-if="card.data.value.directory === 'INACTIVE'" class="console-muted" data-testid="directory-blocks">{{ t('user.directoryBlocks') }}</p>
        <DangerRow v-else-if="card.data.value.status === 'BLOCKED'" :description="t('user.unblockDescription')">
          <HubAction v-if="full" :label="t('user.unblock')" reason="user-limit" />
          <Button v-else :loading="unblock.isPending.value" @click="act(unblock)">{{ t('user.unblock') }}</Button>
        </DangerRow>
        <ProblemMessage :error="unblock.error.value" :rejected="t('refused.unblock')" />
        <DangerRow :description="t('user.eraseDescription')">
          <ConfirmDialog
            :title="t('user.eraseTitle', { login })"
            :confirm-label="t('user.eraseConfirm')"
            :action="() => confirmed(erase)"
            danger
          >
            <template #trigger>
              <Button variant="danger">{{ t('user.erase') }}</Button>
            </template>
            <p>{{ t('user.eraseConsequence') }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" :rejected="t('refused.lastAdmin')" />
            </template>
          </ConfirmDialog>
        </DangerRow>
      </Section>
    </div>
  </template>
</template>

<style scoped>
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

.user-service__mark {
  align-self: flex-start;
}

.user-list__detail {
  font-size: var(--text-sm);
}

@media (min-width: 640px) {
  .user-list__item {
    flex-direction: row;
    flex-wrap: wrap;
    align-items: baseline;
    gap: var(--space-1) var(--space-3);
  }
}
</style>
