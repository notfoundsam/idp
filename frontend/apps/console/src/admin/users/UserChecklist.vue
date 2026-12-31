<script setup lang="ts">
import { loginOf, type ListedUser } from '@idp/api-client'
import { Badge, Button, useI18n } from '@idp/ui'
import { useMutation } from '@tanstack/vue-query'
import { ref } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../../i18n'
import UserMarks from './UserMarks.vue'

/**
 * Users of a service or a group. The checked ones go to [save] at once, which tells the outcome: this list
 * is gone once nobody is left in it. Without [save] it only shows them. [needsEmail] marks whom the service refuses for lack of an email.
 */
const props = defineProps<{ users: readonly ListedUser[]; submitLabel?: string; save?: (ids: string[]) => Promise<unknown>; needsEmail?: boolean }>()
const emit = defineEmits<{ started: [] }>()
const { t } = useI18n(CONSOLE_TEXTS)

const checked = ref<string[]>([])
const saving = useMutation({
  mutationFn: (ids: string[]) => props.save?.(ids) ?? Promise.resolve(),
  onSuccess: () => {
    checked.value = []
  },
})

function submit() {
  emit('started')
  saving.mutate(checked.value)
}
</script>

<template>
  <form class="console-form" data-testid="revoke-form" @submit.prevent="submit">
    <ul class="listed-users">
      <li v-for="user in users" :key="user.id" class="listed-user" data-testid="assigned-user">
        <input v-if="save" :id="`revoke-${user.id}`" v-model="checked" type="checkbox" name="revoke" :value="user.id" />
        <span class="listed-user__text">
          <label v-if="save" :for="`revoke-${user.id}`" class="listed-user__login">{{ loginOf(user) }}</label>
          <span v-else class="listed-user__login">{{ loginOf(user) }}</span>
          <span v-if="user.name !== null" class="console-muted">{{ user.name }}</span>
          <UserMarks :role="user.role" :status="user.status">
            <Badge v-if="needsEmail && user.email === null" variant="warning" data-testid="lacks-email">{{ t('service.lacksEmail') }}</Badge>
            <RouterLink :to="{ name: 'user', params: { id: user.id } }">{{ t('service.card') }}</RouterLink>
          </UserMarks>
        </span>
      </li>
    </ul>
    <ProblemMessage :error="saving.error.value" />
    <div v-if="save" class="console-actions">
      <Button type="submit" :loading="saving.isPending.value" :disabled="checked.length === 0">{{ submitLabel }}</Button>
    </div>
  </form>
</template>

<style scoped>
.listed-users {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: 0;
  list-style: none;
}

.listed-user {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.listed-user__text {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.listed-user__login {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}
</style>
