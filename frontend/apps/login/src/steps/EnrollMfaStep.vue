<script setup lang="ts">
import { Banner, Button, Field, registerPasskey, TotpSetup, useI18n } from '@idp/ui'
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
const totpOffered = computed(() => factors.value.includes('TOTP'))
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
    <Banner v-if="!passkeyOffered && !totpOffered" variant="danger">{{ t('enroll.passkeyImpossible') }}</Banner>
    <p v-else>{{ t('enroll.intro') }}</p>
    <form v-if="secret" class="auth-stack" @submit.prevent="confirmTotp">
      <TotpSetup :secret="secret" :host="host" :account="login.state.login" />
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
        v-if="totpOffered"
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

