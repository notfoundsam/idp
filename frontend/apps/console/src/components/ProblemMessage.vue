<script setup lang="ts">
import { needsReauthentication } from '@idp/api-client'
import { Banner, UI_TEXTS, useI18n } from '@idp/ui'
import { REAUTHENTICATION_PATH } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { messageOf } from '../problems'

defineProps<{
  error: unknown
  rejected?: string
}>()
const { t } = useI18n(CONSOLE_TEXTS)
const { t: ui } = useI18n(UI_TEXTS)
</script>

<template>
  <Banner v-if="error" variant="danger">
    {{ messageOf(t, ui, error, rejected) }}
    <a v-if="needsReauthentication(error)" :href="REAUTHENTICATION_PATH">{{ t('problem.signInAgain') }}</a>
  </Banner>
</template>
