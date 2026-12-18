<script setup lang="ts">
import { Banner, Button, Field, NewPassword, Section, useI18n } from '@idp/ui'
import { ref } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { SESSIONS, useChange } from '../queries'
import ProblemMessage from './ProblemMessage.vue'

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const current = ref('')
const password = ref('')
const endOtherSessions = ref(false)
const changed = ref(false)

const change = useChange(
  () => client.changePassword({ currentPassword: current.value, newPassword: password.value, endOtherSessions: endOtherSessions.value }),
  [SESSIONS],
  () => {
    current.value = ''
    password.value = ''
    endOtherSessions.value = false
    changed.value = true
  },
)

function submit() {
  changed.value = false
  change.mutate(undefined)
}
</script>

<template>
  <Section :title="t('password.title')">
    <form class="console-form password-form" @submit.prevent="submit">
      <Field
        id="current-password"
        v-model="current"
        :label="t('password.current')"
        name="current-password"
        type="password"
        autocomplete="current-password"
        required
      />
      <NewPassword v-model="password" />
      <label class="password-form__check">
        <input v-model="endOtherSessions" name="end-other-sessions" type="checkbox" />
        {{ t('password.endOtherSessions') }}
      </label>
      <ProblemMessage :error="change.error.value" :rejected="t('problem.passwordRefused')" />
      <Banner v-if="changed" variant="success" data-testid="password-changed">{{ t('password.changed') }}</Banner>
      <div class="console-actions">
        <Button type="submit" variant="primary" :loading="change.isPending.value">{{ t('password.submit') }}</Button>
      </div>
    </form>
  </Section>
</template>

<style scoped>
.password-form {
  max-width: 28rem;
}

.password-form__check {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--target-min);
}

.password-form__check input {
  flex: none;
}
</style>
