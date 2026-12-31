<script setup lang="ts">
import type { UserCard } from '@idp/api-client'
import { Button, ConfirmDialog, Field, Section, useI18n } from '@idp/ui'
import { computed, ref, watch } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import { SHOWING_USERS, TYPED_LOGIN } from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import type { AdminNotice } from '../store'

const props = defineProps<{ user: UserCard }>()
const emit = defineEmits<{ started: []; done: [notice: AdminNotice] }>()
const { t } = useI18n(CONSOLE_TEXTS)
const { admin } = useConsole()
const entitlements = useEntitlements()
const managesUsers = useFeature('CONSOLE_USERS')

/** The API refuses to take away the only login of a user. */
const removable = computed(() => props.user.username !== null && props.user.email !== null)
const label = computed(() => (props.user.username === null ? t('user.addUsername') : t('user.changeUsername')))

const wanted = ref('')
watch(
  () => props.user.username,
  (username) => {
    wanted.value = username ?? ''
  },
  { immediate: true },
)

/** A link names the username for the password manager, so one handed out before the change has the password saved under the old one. */
const save = useChange((username: string) => admin.changeUsername(props.user.id, username), SHOWING_USERS, () => {
  emit('done', { key: props.user.linkUntil === null ? 'notice.usernameSaved' : 'notice.usernameSavedLinkOut' })
})
const remove = useChange(() => admin.changeUsername(props.user.id, null), SHOWING_USERS, () => {
  emit('done', { key: 'notice.usernameRemoved' })
})

function submit() {
  emit('started')
  save.mutate(wanted.value.trim())
}

function confirmRemoval() {
  emit('started')
  save.reset()
  return remove.mutateAsync(undefined)
}
</script>

<template>
  <Section anchor="username" :title="t('user.username')" :description="user.email === null ? t('user.usernameOnly') : t('user.usernameDescription')">
    <p v-if="user.directory !== null" class="console-muted" data-testid="username-managed">{{ t('user.usernameManaged') }}</p>
    <form v-else-if="managesUsers" class="console-form username-form" data-testid="username-form" @submit.prevent="submit">
      <Field
        id="user-username"
        v-model="wanted"
        v-bind="TYPED_LOGIN"
        :label="t('user.username')"
        :hint="t('users.usernameHint')"
        name="user-username"
        required
      />
      <ProblemMessage :error="save.error.value" :rejected="t('refused.username')" :conflict="t('user.usernameManaged')" />
      <div class="console-actions">
        <Button type="submit" :loading="save.isPending.value">{{ label }}</Button>
        <ConfirmDialog
          v-if="removable"
          :title="t('user.removeUsernameTitle', { username: user.username ?? '' })"
          :confirm-label="t('user.removeUsername')"
          :action="confirmRemoval"
          danger
        >
          <template #trigger>
            <Button>{{ t('user.removeUsername') }}</Button>
          </template>
          <p>{{ t('user.removeUsernameConsequence', { email: user.email ?? '' }) }}</p>
          <template #error="{ error }">
            <ProblemMessage :error="error" :rejected="t('refused.onlyLogin')" :conflict="t('user.usernameManaged')" />
          </template>
        </ConfirmDialog>
      </div>
    </form>
    <div v-else-if="entitlements.data.value" class="console-actions">
      <HubAction :label="label" reason="CONSOLE_USERS" />
    </div>
  </Section>
</template>

<style scoped>
.username-form {
  max-width: 32rem;
}
</style>
