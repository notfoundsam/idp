<script setup lang="ts">
import type { Factor } from '@idp/api-client'
import { Banner, Button, Field, useI18n } from '@idp/ui'
import { computed, ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import { ADD_DEVICE_PATH } from '../pages'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{
  login: Login
  credentials: CredentialsContainer | null
}>()

const { t } = useI18n(LOGIN_TEXTS)

type SecondFactor = Exclude<Factor, 'PASSWORD'>

const PREFERENCE: readonly SecondFactor[] = ['PASSKEY', 'TOTP', 'RECOVERY_CODE']

function instead(factor: SecondFactor): string {
  switch (factor) {
    case 'PASSKEY':
      return t('secondFactor.insteadPasskey')
    case 'TOTP':
      return t('secondFactor.insteadTotp')
    case 'RECOVERY_CODE':
      return t('secondFactor.insteadRecoveryCode')
  }
}

const offered = computed(() =>
  PREFERENCE.filter((factor) => props.login.state.flow?.factors.includes(factor) && (factor !== 'PASSKEY' || props.credentials)),
)
const chosen = ref<SecondFactor | undefined>(offered.value[0])
const code = ref('')

function choose(factor: SecondFactor) {
  chosen.value = factor
  code.value = ''
}

function submitCode() {
  const entered = code.value.trim()
  const client = props.login.client
  return props.login.submit((id) =>
    chosen.value === 'TOTP' ? client.submitTotp(id, entered) : client.submitRecoveryCode(id, entered),
  )
}
</script>

<template>
  <section data-step="SECOND_FACTOR" class="auth-stack">
    <div v-if="chosen === 'PASSKEY' && credentials" class="auth-stack">
      <p>{{ t('secondFactor.passkeyPrompt') }}</p>
      <ProblemMessage :state="login.state" />
      <Button variant="primary" block :loading="login.state.busy" @click="login.submitPasskey(credentials)">
        {{ t('secondFactor.usePasskey') }}
      </Button>
      <div class="second-factor__elsewhere">
        <p>{{ t('secondFactor.passkeyOnPhone') }}</p>
        <p>
          {{ t('secondFactor.signedInElsewhere') }}
          <a :href="ADD_DEVICE_PATH">{{ t('secondFactor.addThisDevice') }}</a>
        </p>
        <p v-if="offered.length > 1">{{ t('secondFactor.passkeyOutOfReach') }}</p>
      </div>
    </div>
    <form v-else-if="chosen === 'TOTP'" class="auth-stack" @submit.prevent="submitCode">
      <Field
        id="totp"
        v-model="code"
        :label="t('totp.label')"
        name="totp"
        type="text"
        inputmode="numeric"
        autocomplete="one-time-code"
        pattern="[0-9 ]*"
        required
      />
      <ProblemMessage :state="login.state" />
      <Button type="submit" variant="primary" block :loading="login.state.busy">{{ t('secondFactor.verify') }}</Button>
    </form>
    <form v-else-if="chosen === 'RECOVERY_CODE'" class="auth-stack" @submit.prevent="submitCode">
      <Field
        id="recovery-code"
        v-model="code"
        :label="t('secondFactor.recoveryCode')"
        name="recovery-code"
        type="text"
        autocomplete="off"
        autocapitalize="none"
        spellcheck="false"
        required
      />
      <ProblemMessage :state="login.state" />
      <Button type="submit" variant="primary" block :loading="login.state.busy">{{ t('secondFactor.verify') }}</Button>
    </form>
    <Banner v-else variant="danger">{{ t('secondFactor.noMethod') }}</Banner>
    <ul v-if="offered.length > 1" class="second-factor__others">
      <li v-for="factor in offered.filter((it) => it !== chosen)" :key="factor">
        <Button variant="ghost" block @click="choose(factor)">{{ instead(factor) }}</Button>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.second-factor__elsewhere {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.second-factor__others {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: 0;
  list-style: none;
}
</style>
