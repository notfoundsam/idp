<script setup lang="ts">
import { Button, ConfirmDialog, useI18n } from '@idp/ui'
import ProblemMessage from '../../../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../../../i18n'

/** Says what the sync does before it starts, and for how many people. */
defineProps<{ people: number; action: () => Promise<unknown> }>()
const { t } = useI18n(CONSOLE_TEXTS)
</script>

<template>
  <ConfirmDialog :title="t('provisioning.activateTitle')" :confirm-label="t('provisioning.activateConfirm')" :action="action">
    <template #trigger>
      <Button variant="primary">{{ t('provisioning.activate') }}</Button>
    </template>
    <p>{{ t('provisioning.activateConsequence', { count: people }) }}</p>
    <p>{{ t('provisioning.takeover') }}</p>
    <template #error="{ error }">
      <ProblemMessage :error="error" :conflict="t('provisioning.movedOn')" />
    </template>
  </ConfirmDialog>
</template>
