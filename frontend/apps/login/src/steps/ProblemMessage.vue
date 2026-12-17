<script setup lang="ts">
import { UI_TEXTS, useI18n } from '@idp/ui'
import type { Problem } from '../login'
import { messageOf } from '../messages'

defineProps<{
  state: { problem: Problem | null; retryAfter: number | null }
  rejected?: string
}>()
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <p v-if="state.problem" role="alert">
    {{ state.problem === 'rejected' && rejected ? rejected : messageOf(t, state.problem, state.retryAfter) }}
  </p>
</template>
