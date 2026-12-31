<script setup lang="ts">
import type { Client, DeviceProof } from '@idp/api-client'
import { Banner, Button, Field, RecoveryCodeList, registerPasskey, useI18n } from '@idp/ui'
import { ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import { LOGIN_PATH } from '../pages'
import { createRecovery } from '../recovery'
import ProblemMessage from '../steps/ProblemMessage.vue'

const props = defineProps<{ client: Client; token: string | null; credentials: CredentialsContainer | null }>()

const { t } = useI18n(LOGIN_TEXTS)
const recovery = createRecovery()
const login = ref('')
const code = ref('')
const recoveryCodes = ref<string[]>([])
const failure = ref<'code' | 'passkey' | 'already-here'>('code')

function rejected(): string {
  switch (failure.value) {
    case 'code':
      return t('addDevice.refused')
    case 'passkey':
      return t('addDevice.notCreated')
    case 'already-here':
      return t('addDevice.alreadyHere')
  }
}

function add(credentials: CredentialsContainer) {
  const proof: DeviceProof = props.token === null ? { login: login.value.trim(), code: code.value.trim() } : { token: props.token }
  return recovery.send(async () => {
    failure.value = 'code'
    const { options, login: account } = await props.client.beginDevicePasskey(proof)
    try {
      const passkey = await registerPasskey(credentials, options, account)
      recoveryCodes.value = (await props.client.finishDevicePasskey({ proof, passkey })).recoveryCodes
    } catch (error) {
      if (error instanceof DOMException) failure.value = error.name === 'InvalidStateError' ? 'already-here' : 'passkey'
      throw error
    }
  })
}
</script>

<template>
  <Banner v-if="credentials === null" variant="danger">{{ t('addDevice.unsupported') }}</Banner>
  <template v-else-if="recovery.state.done">
    <Banner variant="success" data-testid="device-added">{{ t('addDevice.done') }}</Banner>
    <RecoveryCodeList v-if="recoveryCodes.length > 0" :codes="recoveryCodes" />
    <Button :href="LOGIN_PATH" variant="primary" block>{{ t('link.signIn') }}</Button>
  </template>
  <form v-else class="auth-stack" @submit.prevent="add(credentials)">
    <p>{{ t('addDevice.intro') }}</p>
    <template v-if="token === null">
      <p>{{ t('addDevice.typed') }}</p>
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
      <Field
        id="device-code"
        v-model="code"
        :label="t('addDevice.code')"
        name="device-code"
        type="text"
        autocomplete="off"
        autocapitalize="characters"
        spellcheck="false"
        required
      />
    </template>
    <ProblemMessage :state="recovery.state" :rejected="rejected()" />
    <Button type="submit" variant="primary" block :loading="recovery.state.busy">{{ t('addDevice.submit') }}</Button>
    <p v-if="recovery.state.problem && failure === 'already-here'" class="auth-link">
      <a :href="LOGIN_PATH">{{ t('link.signIn') }}</a>
    </p>
  </form>
</template>
