<script setup lang="ts">
import type { Role, UserStatus } from '@idp/api-client'
import { Banner, Button, Field, useI18n } from '@idp/ui'
import { useMutation } from '@tanstack/vue-query'
import { ref } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { hasStatus, MAX_USERS_PER_CALL, TYPED_LOGIN } from '../admin'
import UserMarks from './UserMarks.vue'

/** Finds each user by the whole email or username into a selection, and hands the selection to [save] at once. */
const props = defineProps<{ submitLabel: string; save: (ids: string[]) => Promise<unknown> }>()
const emit = defineEmits<{ started: [] }>()
const { t } = useI18n(CONSOLE_TEXTS)
const { admin } = useConsole()

interface Picked {
  id: string
  login: string
  role: Role
  status: UserStatus
}

const wanted = ref('')
const picked = ref<Picked[]>([])
const notFound = ref<string | null>(null)
const search = useMutation({
  mutationFn: (login: string) => admin.searchUsers(login),
  onSuccess: (users, login) => {
    const user = users[0]
    if (user === undefined) {
      notFound.value = login
      return
    }
    if (!picked.value.some((it) => it.id === user.id)) picked.value.push({ ...user, login })
    wanted.value = ''
  },
})

function find() {
  notFound.value = null
  search.mutate(wanted.value.trim())
}

function leaveOut(user: string) {
  picked.value = picked.value.filter((it) => it.id !== user)
}

const saving = useMutation({
  mutationFn: (ids: string[]) => props.save(ids),
  onSuccess: () => {
    picked.value = []
  },
})

function submit() {
  emit('started')
  saving.mutate(picked.value.map((it) => it.id))
}
</script>

<template>
  <form class="console-form user-pick" data-testid="pick-form" @submit.prevent="find">
    <Field id="pick-login" v-model="wanted" v-bind="TYPED_LOGIN" :label="t('users.login')" name="pick-login" :placeholder="t('users.findHint')" required />
    <div class="console-actions">
      <Button type="submit" :loading="search.isPending.value" :disabled="picked.length >= MAX_USERS_PER_CALL">{{ t('service.add') }}</Button>
    </div>
  </form>
  <ProblemMessage :error="search.error.value" />
  <p v-if="notFound !== null" class="console-muted" data-testid="pick-no-user">{{ t('users.noUser', { login: notFound }) }}</p>
  <template v-if="picked.length > 0">
    <ul class="picked-users">
      <li v-for="user in picked" :key="user.id" class="picked-user" data-testid="picked-user">
        <span class="picked-user__text">
          <span class="picked-user__login">{{ user.login }}</span>
          <UserMarks :role="user.role" :status="user.status" />
        </span>
        <Button @click="leaveOut(user.id)">{{ t('service.leaveOut') }}</Button>
      </li>
    </ul>
    <Banner v-if="hasStatus(saving.error.value, 404)" variant="danger">{{ t('refused.userGone') }}</Banner>
    <ProblemMessage v-else :error="saving.error.value" />
    <div class="console-actions">
      <Button variant="primary" :loading="saving.isPending.value" @click="submit">{{ submitLabel }}</Button>
    </div>
  </template>
</template>

<style scoped>
.user-pick {
  max-width: 32rem;
}

.picked-users {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: 0;
  list-style: none;
}

.picked-user {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.picked-user__text {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.picked-user__login {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}
</style>
