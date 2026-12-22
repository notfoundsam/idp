<script setup lang="ts">
import { Button, Field, signInWithPasskey, useI18n } from '@idp/ui'
import { ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{
  login: Login
  credentials: CredentialsContainer | null
}>()

const { t } = useI18n(LOGIN_TEXTS)
const name = ref(props.login.state.login ?? '')

function next() {
  const entered = name.value.trim()
  props.login.remember(entered)
  return props.login.submit((id) => props.login.client.submitLogin(id, entered))
}

/** A discoverable passkey picks the account itself, which may not be the one typed before. */
function passkey(credentials: CredentialsContainer) {
  props.login.remember(null)
  return props.login.answerChallenge(
    (id) => props.login.client.beginPasskeyLogin(id),
    async (id, options) => props.login.client.submitPasskey(id, await signInWithPasskey(credentials, options)),
  )
}
</script>

<template>
  <form data-step="IDENTIFY" class="auth-stack" @submit.prevent="next">
    <Field
      id="login"
      v-model="name"
      :label="t('email.label')"
      name="username"
      type="text"
      inputmode="email"
      autocomplete="username webauthn"
      autocapitalize="none"
      spellcheck="false"
      required
    />
    <ProblemMessage :state="login.state" />
    <Button type="submit" variant="primary" block :loading="login.state.busy">{{ t('identify.next') }}</Button>
  </form>
  <template v-if="credentials">
    <p class="identify__or">{{ t('identify.or') }}</p>
    <Button block :disabled="login.state.busy" @click="passkey(credentials)">{{ t('identify.passkey') }}</Button>
  </template>
</template>

<style scoped>
.identify__or {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.identify__or::before,
.identify__or::after {
  content: '';
  flex: 1;
  border-top: 1px solid var(--color-border);
}
</style>
