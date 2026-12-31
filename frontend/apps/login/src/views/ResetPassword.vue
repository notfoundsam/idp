<script setup lang="ts">
import type { Client } from '@idp/api-client'
import { Banner, Button, NewPassword, useI18n } from '@idp/ui'
import { ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import { FORGOT_PASSWORD_PATH, LOGIN_PATH } from '../pages'
import { createRecovery } from '../recovery'
import LinkUsername from '../steps/LinkUsername.vue'
import ProblemMessage from '../steps/ProblemMessage.vue'

const props = defineProps<{ client: Client; token: string | null; username: string | null }>()

const { t } = useI18n(LOGIN_TEXTS)
const recovery = createRecovery()
const password = ref('')

function send(token: string) {
  const entered = password.value
  return recovery.send(() => props.client.confirmPasswordReset(token, entered))
}
</script>

<template>
  <Banner v-if="token === null" variant="danger">{{ t('problem.brokenLink') }}</Banner>
  <template v-else-if="recovery.state.done">
    <Banner variant="success" data-testid="password-changed">{{ t('reset.done') }}</Banner>
    <p class="auth-link"><a :href="LOGIN_PATH">{{ t('link.signIn') }}</a></p>
  </template>
  <template v-else>
    <form class="auth-stack" @submit.prevent="send(token)">
      <LinkUsername :username="username" />
      <NewPassword v-model="password" />
      <ProblemMessage :state="recovery.state" :rejected="t('problem.passwordLinkRefused')" />
      <Button type="submit" variant="primary" block :loading="recovery.state.busy">{{ t('newPassword.submit') }}</Button>
    </form>
    <p class="auth-link"><a :href="FORGOT_PASSWORD_PATH">{{ t('reset.newLink') }}</a></p>
  </template>
</template>
