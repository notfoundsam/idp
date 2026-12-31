<script setup lang="ts">
import { Banner, Button, useI18n } from '@idp/ui'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { SESSIONS, useChange } from '../queries'
import { useAccountStore, type ChangedFactor } from '../store'
import ProblemMessage from './ProblemMessage.vue'

defineProps<{ factor: ChangedFactor }>()

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const store = useAccountStore()

const end = useChange(() => client.endOtherSessions(), [SESSIONS], () => {
  store.sessionsEnded = true
})
</script>

<template>
  <template v-if="store.changedFactor === factor">
    <Banner v-if="!store.sessionsEnded" variant="warning" data-testid="end-sessions-offer">
      <p>{{ t('offer.text') }}</p>
      <ProblemMessage :error="end.error.value" />
      <template #actions>
        <Button variant="primary" :loading="end.isPending.value" @click="end.mutate(undefined)">{{ t('offer.endSessions') }}</Button>
        <Button variant="ghost" :disabled="end.isPending.value" @click="store.changedFactor = null">{{ t('offer.notNow') }}</Button>
      </template>
    </Banner>
    <Banner v-else variant="success" data-testid="notice">{{ t('notice.sessionsEnded') }}</Banner>
  </template>
</template>
