<script setup lang="ts">
import type { Client } from '@idp/api-client'
import { Banner, Button, useI18n } from '@idp/ui'
import { LOGIN_TEXTS } from '../i18n'
import { LOGIN_PATH } from '../pages'
import { createRecovery } from '../recovery'
import ProblemMessage from '../steps/ProblemMessage.vue'

const props = defineProps<{ client: Client; token: string | null }>()

const { t } = useI18n(LOGIN_TEXTS)
const recovery = createRecovery()

function confirm(token: string) {
  return recovery.send(() => props.client.confirmEmailChange(token))
}
</script>

<template>
  <Banner v-if="token === null" variant="danger">{{ t('problem.brokenLink') }}</Banner>
  <template v-else-if="recovery.state.done">
    <Banner variant="success" data-testid="email-changed">{{ t('confirmEmail.done') }}</Banner>
    <p class="auth-link"><a :href="LOGIN_PATH">{{ t('link.signIn') }}</a></p>
  </template>
  <form v-else class="auth-stack" @submit.prevent="confirm(token)">
    <p>{{ t('confirmEmail.intro') }}</p>
    <ProblemMessage :state="recovery.state" :rejected="t('problem.linkRefused')" />
    <Button type="submit" variant="primary" block :loading="recovery.state.busy">{{ t('confirmEmail.submit') }}</Button>
  </form>
</template>
