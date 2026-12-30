<script setup lang="ts">
import { PageHeader, useI18n } from '@idp/ui'
import { computed } from 'vue'
import EndSessionsOffer from '../components/EndSessionsOffer.vue'
import NewRecoveryCodes from '../components/NewRecoveryCodes.vue'
import NewDeviceSection from '../components/NewDeviceSection.vue'
import PasskeysSection from '../components/PasskeysSection.vue'
import PasswordSection from '../components/PasswordSection.vue'
import ProblemMessage from '../components/ProblemMessage.vue'
import RecoveryCodesSection from '../components/RecoveryCodesSection.vue'
import TotpSection from '../components/TotpSection.vue'
import { CONSOLE_TEXTS } from '../i18n'
import { useFactors, useSessions } from '../queries'

const { t } = useI18n(CONSOLE_TEXTS)
const factors = useFactors()
const sessions = useSessions()
const email = computed(() => sessions.data.value?.email ?? null)
</script>

<template>
  <PageHeader :title="t('nav.security')" :description="t('security.description')" />
  <div class="console-stack">
    <NewRecoveryCodes />
    <EndSessionsOffer />
    <PasswordSection />
    <ProblemMessage :error="factors.error.value" />
    <p v-if="factors.isPending.value && !factors.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
    <template v-if="factors.data.value">
      <TotpSection :factors="factors.data.value" :email="email" />
      <PasskeysSection :factors="factors.data.value" :email="email" />
      <NewDeviceSection />
      <RecoveryCodesSection :factors="factors.data.value" />
    </template>
  </div>
</template>
