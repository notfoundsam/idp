<script setup lang="ts">
import { Button, useI18n } from '@idp/ui'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import ProblemMessage from './ProblemMessage.vue'

defineProps<{ login: Login }>()
const { t } = useI18n(LOGIN_TEXTS)
</script>

<template>
  <section data-step="PASSKEY_OFFER" class="auth-stack">
    <p>{{ t('offer.intro') }}</p>
    <p>{{ t('offer.later') }}</p>
    <ProblemMessage :state="login.state" :rejected="t('offer.notCreated')" />
    <Button variant="primary" block :loading="login.state.busy" @click="login.acceptPasskey()">{{ t('offer.accept') }}</Button>
    <Button variant="ghost" block :disabled="login.state.busy" @click="login.declinePasskey()">{{ t('offer.decline') }}</Button>
  </section>
</template>
