<script setup lang="ts">
import { Banner, UI_TEXTS, useI18n } from '@idp/ui'
import { LOGIN_TEXTS } from '../i18n'
import type { Problem } from '../login'
import { messageOf } from '../problems'

defineProps<{
  state: { problem: Problem | null; retryAfter: number | null }
  rejected?: string
}>()
const ui = useI18n(UI_TEXTS).t
const { t } = useI18n(LOGIN_TEXTS)
</script>

<template>
  <Banner v-if="state.problem" variant="danger">
    {{ state.problem === 'rejected' && rejected ? rejected : messageOf(t, ui, state.problem, state.retryAfter) }}
  </Banner>
</template>
