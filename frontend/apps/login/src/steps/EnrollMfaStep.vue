<script setup lang="ts">
import { Button, Field, grouped, otpauthUri, QrCode, registerPasskey, useI18n } from '@idp/ui'
import { computed, ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{
  login: Login
  credentials: CredentialsContainer | null
  host: string
}>()

const { t } = useI18n(LOGIN_TEXTS)
const factors = computed(() => props.login.state.flow?.factors ?? [])
const passkeyOffered = computed(() => factors.value.includes('PASSKEY') && props.credentials !== null)
const secret = ref<string | null>(null)
const code = ref('')

async function beginTotp() {
  const enrollment = await props.login.fetchFor((id) => props.login.client.beginTotpEnrollment(id))
  if (enrollment !== null) secret.value = enrollment.secret
}

function confirmTotp() {
  const entered = code.value.trim()
  return props.login.enroll((id) => props.login.client.confirmTotpEnrollment(id, entered))
}

async function passkey(credentials: CredentialsContainer) {
  const options = await props.login.fetchFor((id) => props.login.client.beginPasskeyEnrollment(id))
  if (options === null) return
  const label = props.login.state.login ?? props.host
  await props.login.enroll(async (id) =>
    props.login.client.finishPasskeyEnrollment(id, await registerPasskey(credentials, options, label)),
  )
}
</script>

<template>
  <section data-step="ENROLL_MFA" class="auth-stack">
    <p>{{ t('enroll.intro') }}</p>
    <form v-if="secret" class="auth-stack" @submit.prevent="confirmTotp">
      <p>{{ t('enroll.scan') }}</p>
      <QrCode class="enroll__qr" :value="otpauthUri(secret, host, login.state.login)" />
      <p class="enroll__key">
        <span class="enroll__key-label">{{ t('enroll.key') }}</span>
        <code data-testid="totp-secret">{{ grouped(secret) }}</code>
      </p>
      <p><a :href="otpauthUri(secret, host, login.state.login)">{{ t('enroll.openApp') }}</a></p>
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
      <Button type="submit" variant="primary" block :loading="login.state.busy">{{ t('enroll.confirm') }}</Button>
    </form>
    <template v-else>
      <ProblemMessage :state="login.state" />
      <Button
        v-if="passkeyOffered && credentials"
        variant="primary"
        block
        :loading="login.state.busy"
        @click="passkey(credentials)"
      >
        {{ t('enroll.passkey') }}
      </Button>
      <Button
        v-if="factors.includes('TOTP')"
        :variant="passkeyOffered ? 'secondary' : 'primary'"
        block
        :loading="!passkeyOffered && login.state.busy"
        :disabled="login.state.busy"
        @click="beginTotp"
      >
        {{ t('enroll.totp') }}
      </Button>
    </template>
  </section>
</template>

<style scoped>
.enroll__qr {
  align-self: center;
  max-width: 100%;
  height: auto;
  padding: var(--space-2);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: var(--color-surface);
}

.enroll__key {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
}

.enroll__key-label {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.enroll__key code {
  font-size: var(--text-base);
  letter-spacing: 0.05em;
  overflow-wrap: anywhere;
}
</style>
