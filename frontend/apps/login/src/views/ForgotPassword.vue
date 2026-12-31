<script setup lang="ts">
import type { Client } from '@idp/api-client'
import { Banner, Button, Field, useI18n } from '@idp/ui'
import { ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import { createRecovery } from '../recovery'
import ProblemMessage from '../steps/ProblemMessage.vue'

const props = defineProps<{ client: Client }>()

const { t } = useI18n(LOGIN_TEXTS)
const recovery = createRecovery()
const login = ref('')

function send() {
  const entered = login.value.trim()
  return recovery.send(() => props.client.requestPasswordReset(entered))
}
</script>

<template>
  <Banner v-if="recovery.state.done" variant="success" data-testid="reset-requested">{{ t('forgot.sent') }}</Banner>
  <form v-else class="auth-stack" @submit.prevent="send">
    <p>{{ t('forgot.intro') }}</p>
    <Field
      id="login"
      v-model="login"
      :label="t('login.label')"
      name="username"
      type="text"
      inputmode="email"
      autocomplete="username"
      autocapitalize="none"
      spellcheck="false"
      required
    />
    <ProblemMessage :state="recovery.state" />
    <Button type="submit" variant="primary" block :loading="recovery.state.busy">{{ t('forgot.submit') }}</Button>
  </form>
  <p data-testid="no-email">{{ t('forgot.noEmail') }}</p>
</template>
