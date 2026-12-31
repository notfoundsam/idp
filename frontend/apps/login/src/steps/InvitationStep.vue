<script setup lang="ts">
import { Button, NewPassword, useI18n } from '@idp/ui'
import { ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import LinkUsername from './LinkUsername.vue'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{ login: Login; username: string | null }>()

const { t } = useI18n(LOGIN_TEXTS)
const password = ref('')

function accept() {
  return props.login.acceptInvitation(password.value)
}
</script>

<template>
  <form data-step="INVITATION" class="auth-stack" @submit.prevent="accept">
    <p>{{ t('invitation.intro') }}</p>
    <LinkUsername :username="username" />
    <NewPassword v-model="password" />
    <ProblemMessage :state="login.state" :rejected="t('problem.invitationRefused')" />
    <Button type="submit" variant="primary" block :loading="login.state.busy">{{ t('newPassword.submit') }}</Button>
  </form>
</template>
