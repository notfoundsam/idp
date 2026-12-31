<script setup lang="ts">
import { PageHeader, useI18n } from '@idp/ui'
import EmailSection from '../components/EmailSection.vue'
import NewRecoveryCodes from '../components/NewRecoveryCodes.vue'
import NewDeviceSection from '../components/NewDeviceSection.vue'
import PasskeysSection from '../components/PasskeysSection.vue'
import PasswordSection from '../components/PasswordSection.vue'
import ProblemMessage from '../components/ProblemMessage.vue'
import RecoveryCodesSection from '../components/RecoveryCodesSection.vue'
import TotpSection from '../components/TotpSection.vue'
import { CONSOLE_TEXTS } from '../i18n'
import { useFactors, useLogin } from '../queries'

const { t } = useI18n(CONSOLE_TEXTS)
const factors = useFactors()
const login = useLogin()
</script>

<template>
  <PageHeader :title="t('nav.security')" :description="t('security.description')" />
  <NewRecoveryCodes />
  <div class="console-stack">
    <PasswordSection />
    <EmailSection />
    <ProblemMessage :error="factors.error.value" />
    <p v-if="factors.isPending.value && !factors.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
    <template v-if="factors.data.value">
      <TotpSection :factors="factors.data.value" :login="login" />
      <PasskeysSection :factors="factors.data.value" :login="login" />
      <NewDeviceSection />
      <RecoveryCodesSection :factors="factors.data.value" />
    </template>
  </div>
</template>
