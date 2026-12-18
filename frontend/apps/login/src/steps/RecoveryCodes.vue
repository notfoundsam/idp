<script setup lang="ts">
import { Button, RecoveryCodeList, useI18n } from '@idp/ui'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import ProblemMessage from './ProblemMessage.vue'

defineProps<{ login: Login }>()
const { t } = useI18n(LOGIN_TEXTS)
</script>

<template>
  <section data-step="RECOVERY_CODES" class="auth-stack">
    <RecoveryCodeList :codes="login.state.recoveryCodes" />
    <ProblemMessage :state="login.state" />
    <Button variant="primary" block :loading="login.state.busy" @click="login.codesSaved()">{{ t('recoveryCodes.saved') }}</Button>
  </section>
</template>
