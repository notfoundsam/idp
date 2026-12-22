<script setup lang="ts">
import { Button, Field, useI18n } from '@idp/ui'
import { ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import { FORGOT_PASSWORD_PATH } from '../pages'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{ login: Login }>()

const { t } = useI18n(LOGIN_TEXTS)
const password = ref('')

function next() {
  const entered = password.value
  return props.login.submit((id) => props.login.client.submitPassword(id, entered))
}
</script>

<template>
  <form data-step="PASSWORD" class="auth-stack" @submit.prevent="next">
    <input v-if="login.state.login" type="text" name="username" autocomplete="username" :value="login.state.login" hidden readonly />
    <Field
      id="password"
      v-model="password"
      :label="t('password.label')"
      name="password"
      type="password"
      autocomplete="current-password"
      required
    />
    <ProblemMessage :state="login.state" />
    <Button type="submit" variant="primary" block :loading="login.state.busy">{{ t('password.submit') }}</Button>
  </form>
  <p class="auth-link"><a :href="FORGOT_PASSWORD_PATH">{{ t('password.forgot') }}</a></p>
</template>
