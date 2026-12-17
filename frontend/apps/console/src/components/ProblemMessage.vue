<script setup lang="ts">
import { needsReauthentication } from '@idp/api-client'
import { UI_TEXTS, useI18n } from '@idp/ui'
import { REAUTHENTICATION_PATH } from '../context'
import { messageOf } from '../messages'

defineProps<{
  error: unknown
  rejected?: string
}>()
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <p v-if="error" role="alert">
    {{ messageOf(t, error, rejected) }}
    <a v-if="needsReauthentication(error)" :href="REAUTHENTICATION_PATH">Sign in again</a>
  </p>
</template>
