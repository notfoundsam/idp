<script setup lang="ts">
import { lacksFeature, reachedUserLimit, type FoundUser, type InvitationRequest, type Role } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, Dialog, Field, Meter, PageHeader, Section, useI18n } from '@idp/ui'
import { ChevronRight } from '@lucide/vue'
import { useMutation, useQueryClient } from '@tanstack/vue-query'
import { computed, reactive, ref, useTemplateRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useLogout } from '../../logout'
import { GROUPS, hasStatus, isFull, ROLES, roleOf, TYPED_LOGIN, useAwaitingLink, useGroups, USERS } from '../admin'
import { ENTITLEMENTS, useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import { noticeText, useAdminStore } from '../store'
import UserList from './UserList.vue'
import UserMarks from './UserMarks.vue'

const { admin } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const router = useRouter()
const store = useAdminStore()
const queries = useQueryClient()
const entitlements = useEntitlements()
const managesUsers = useFeature('CONSOLE_USERS')
const full = computed(() => entitlements.data.value !== undefined && isFull(entitlements.data.value))
const awaiting = useAwaitingLink()
const limitText = computed(() => (entitlements.data.value ? t(`users.limit.${entitlements.data.value.plan}` as const) : ''))
const { logout } = useLogout()
const notice = ref(store.take())

const wanted = ref('')
const found = ref<{ login: string; users: FoundUser[] } | null>(null)
const search = useMutation({
  mutationFn: (login: string) => admin.searchUsers(login),
  onSuccess: (users, login) => {
    found.value = { login, users }
  },
})

function find() {
  notice.value = null
  found.value = null
  search.mutate(wanted.value.trim())
}

const inviting = ref(false)
const invitee = reactive({ name: '', email: '', username: '' })
const role = ref<Role>('USER')
const joins = useFeature('GROUPS')
const groups = useGroups()
/** The directory alone decides who is in a group it manages. */
const offered = computed(() => (joins.value ? (groups.data.value ?? []).filter((it) => !it.managed) : []))
const joining = ref<string[]>([])
const invitation = computed<InvitationRequest>(() => ({
  name: invitee.name.trim() || undefined,
  email: invitee.email.trim() || undefined,
  username: invitee.username.trim() || undefined,
  role: role.value,
  groupIds: joining.value.length > 0 ? joining.value : undefined,
}))

const invite = useMutation({
  mutationFn: (wanted: InvitationRequest) => admin.inviteUser(wanted),
  onSuccess: async (invited, { email, username }) => {
    store.notice = email ? { key: 'notice.invited', name: email } : { key: 'notice.added', name: username ?? '' }
    store.handOver = email ? null : invited.id
    for (const queryKey of [ENTITLEMENTS, USERS, GROUPS]) void queries.invalidateQueries({ queryKey })
    await router.push({ name: 'user', params: { id: invited.id } })
  },
})

const form = useTemplateRef<HTMLFormElement>('form')
const submitted = ref(false)
const lacksLogin = computed(() => {
  if (invitation.value.email !== undefined) return null
  if (role.value === 'TENANT_ADMIN') return t('users.adminNeedsEmail')
  return invitation.value.username === undefined ? t('users.loginMissing') : null
})

function submitInvitation() {
  submitted.value = true
  if (lacksLogin.value === null) invite.mutate(invitation.value)
  else form.value?.querySelector<HTMLInputElement>('#invite-email')?.focus()
}

/**
 * A refusal for the plan or the limit opens its explanation, which takes the place of the form, so the page keeps the reason: the
 * banner of the limit once the count is read anew, or the refusal itself.
 */
watch(
  () => store.refusal,
  (refusal) => {
    if (refusal !== null) inviting.value = false
  },
)
/** Gone, or handed to the directory since the page read them: the API invites nobody then. */
const groupGone = computed(() => hasStatus(invite.error.value, 404) || (hasStatus(invite.error.value, 409) && !reachedUserLimit(invite.error.value)))
const refused = computed(() => {
  const error = invite.error.value
  return lacksFeature(error) || (reachedUserLimit(error) && !full.value) ? error : null
})

watch(inviting, (open) => {
  if (!open) return
  invite.reset()
  Object.assign(invitee, { name: '', email: '', username: '' })
  submitted.value = false
  role.value = 'USER'
  joining.value = []
  void groups.refetch()
})

/** The session of this page ends too, so the page signs out the way the account menu does. */
const endAll = useMutation({ mutationFn: () => admin.endAllSessions(), onSuccess: () => logout() })
</script>

<template>
  <PageHeader :title="t('nav.users')" :description="t('users.description')">
    <template v-if="entitlements.data.value" #meta>
      <div class="users-usage">
        <Meter
          :label="t('plan.users')"
          :used="entitlements.data.value.usage.MAX_USERS"
          :limit="entitlements.data.value.limits.MAX_USERS"
          data-testid="user-count"
        />
        <p v-if="entitlements.data.value.limits.MAX_USERS !== null" class="console-muted users-usage__hint">{{ t('plan.usersHint') }}</p>
      </div>
    </template>
    <template v-if="entitlements.data.value" #actions>
      <RouterLink :to="{ name: 'import' }" class="users-import">{{ t('users.import') }}</RouterLink>
      <HubAction v-if="!managesUsers" :label="t('users.invite')" reason="CONSOLE_USERS" variant="primary" />
      <HubAction v-else-if="full" :label="t('users.invite')" reason="user-limit" variant="primary" />
      <Dialog v-else v-model:open="inviting" :title="t('users.invite')" :description="t('users.inviteDescription')">
        <template #trigger>
          <Button variant="primary">{{ t('users.invite') }}</Button>
        </template>
        <form ref="form" class="console-form" data-testid="invite-form" @submit.prevent="submitInvitation">
          <Field id="invite-name" v-model="invitee.name" :label="t('user.name')" name="invite-name" autocomplete="off" maxlength="200" />
          <Field
            id="invite-email"
            v-model="invitee.email"
            :label="t('user.email')"
            :hint="role === 'TENANT_ADMIN' && !submitted ? t('users.adminNeedsEmail') : undefined"
            :error="submitted ? lacksLogin : null"
            name="invite-email"
            type="email"
            autocomplete="off"
          />
          <Field
            id="invite-username"
            v-model="invitee.username"
            v-bind="TYPED_LOGIN"
            :label="t('user.username')"
            :hint="t('users.usernameHint')"
            name="invite-username"
          />
          <Field id="invite-role" :label="t('users.inviteRole')">
            <template #default="{ control }">
              <select v-bind="control" v-model="role" name="invite-role">
                <option v-for="option in ROLES" :key="option" :value="option">{{ roleOf(t, option) }}</option>
              </select>
            </template>
          </Field>
          <fieldset v-if="offered.length > 0" class="invite-groups">
            <legend class="invite-groups__legend">{{ t('nav.groups') }}</legend>
            <p class="console-muted">{{ t('users.inviteGroups') }}</p>
            <div class="invite-groups__list">
              <label v-for="group in offered" :key="group.id" class="invite-groups__item">
                <input v-model="joining" type="checkbox" name="invite-groups" :value="group.id" />
                {{ group.name }}
              </label>
            </div>
          </fieldset>
          <Banner v-if="groupGone" variant="danger">{{ t('refused.inviteGroup') }}</Banner>
          <ProblemMessage v-else :error="invite.error.value" :rejected="t('refused.invitation')" />
          <div class="console-actions">
            <Button type="submit" variant="primary" :loading="invite.isPending.value">{{ t('users.inviteSubmit') }}</Button>
          </div>
        </form>
      </Dialog>
    </template>
  </PageHeader>

  <div class="console-stack">
    <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>
    <Banner v-if="full" variant="warning" data-testid="user-limit">{{ limitText }}</Banner>
    <ProblemMessage v-if="!inviting" :error="refused" />
    <Banner v-if="awaiting.data.value" data-testid="awaiting-link">
      {{ t('users.awaitLink', { count: awaiting.data.value }) }}
      <template #actions>
        <RouterLink :to="{ name: 'links' }" data-testid="to-links">{{ t('links.open') }}</RouterLink>
      </template>
    </Banner>

    <Section>
      <form class="users-search" data-testid="search-form" @submit.prevent="find">
        <Field
          id="search-login"
          v-model="wanted"
          v-bind="TYPED_LOGIN"
          :label="t('users.login')"
          name="search-login"
          :placeholder="t('users.findHint')"
          required
        />
        <Button type="submit" :loading="search.isPending.value">{{ t('users.find') }}</Button>
      </form>
      <ProblemMessage :error="search.error.value" />
      <template v-if="found">
        <ul v-if="found.users.length > 0" class="users-found">
          <li v-for="user in found.users" :key="user.id" data-testid="found-user">
            <RouterLink class="found-user" :to="{ name: 'user', params: { id: user.id } }">
              <span class="found-user__text">
                <span class="found-user__login">{{ found.login }}</span>
                <UserMarks :role="user.role" :status="user.status" />
              </span>
              <ChevronRight class="found-user__go" :size="20" aria-hidden="true" />
            </RouterLink>
          </li>
        </ul>
        <p v-else class="console-muted" data-testid="no-user">{{ t('users.noUser', { login: found.login }) }}</p>
      </template>
      <UserList />
    </Section>

    <Section anchor="danger" :title="t('page.dangerZone')" danger>
      <p class="console-muted">{{ t('users.endAllDescription') }}</p>
      <div class="console-actions">
        <ConfirmDialog
          :title="t('users.endAllTitle')"
          :confirm-label="t('users.endAllConfirm')"
          :action="() => endAll.mutateAsync(undefined)"
          danger
        >
          <template #trigger>
            <Button variant="danger">{{ t('users.endAll') }}</Button>
          </template>
          <p>{{ t('users.endAllConsequence') }}</p>
          <template #error="{ error }">
            <ProblemMessage :error="error" />
          </template>
        </ConfirmDialog>
      </div>
    </Section>
  </div>
</template>

<style scoped>
.invite-groups {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: 0;
  border: 0;
}

.invite-groups__legend {
  font-weight: var(--weight-medium);
}

.invite-groups__list {
  max-height: 14rem;
  overflow-y: auto;
}

.invite-groups__item {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--target-min);
  overflow-wrap: anywhere;
}

.users-usage {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  max-width: 24rem;
}

.users-usage__hint {
  font-size: var(--text-sm);
}

.users-search {
  display: flex;
  align-items: flex-end;
  gap: var(--space-2);
  max-width: 36rem;
}

.users-search > :first-child {
  flex: 1;
  min-width: 0;
}

.users-import {
  display: inline-flex;
  align-items: center;
  min-height: var(--target-min);
}

.users-found {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: 0;
  list-style: none;
}

.found-user {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  min-height: var(--target-min);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  color: inherit;
  text-decoration: none;
}

.found-user:hover {
  border-color: var(--color-accent);
  background: var(--color-surface-muted);
}

.found-user__text {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.found-user__login {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.found-user__go {
  flex: none;
  color: var(--color-text-muted);
}
</style>
