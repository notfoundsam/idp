<script setup lang="ts">
import { Button, Dialog, RecoveryCodeList, useI18n } from '@idp/ui'
import { CONSOLE_TEXTS } from '../i18n'
import { useAccountStore } from '../store'

const { t } = useI18n(CONSOLE_TEXTS)
const store = useAccountStore()
</script>

<template>
  <Dialog :open="store.recoveryCodes.length > 0" :title="t('recovery.newTitle')" persistent>
    <RecoveryCodeList :codes="store.recoveryCodes" />
    <template #actions>
      <Button variant="primary" @click="store.recoveryCodes = []">{{ t('recovery.saved') }}</Button>
    </template>
  </Dialog>
</template>
