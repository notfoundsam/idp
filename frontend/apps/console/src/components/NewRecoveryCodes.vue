<script setup lang="ts">
import { Button, RecoveryCodeList, Section, useI18n } from '@idp/ui'
import { CONSOLE_TEXTS } from '../i18n'
import { useAccountStore } from '../store'

const { t } = useI18n(CONSOLE_TEXTS)
const store = useAccountStore()
</script>

<template>
  <Section v-if="store.recoveryCodes.length > 0" :title="t('recovery.newTitle')" class="new-codes">
    <RecoveryCodeList :codes="store.recoveryCodes" />
    <div class="console-actions">
      <Button variant="primary" @click="store.recoveryCodes = []">{{ t('recovery.saved') }}</Button>
    </div>
  </Section>
</template>

<style scoped>
.new-codes {
  border-color: var(--color-success-border);
}
</style>
