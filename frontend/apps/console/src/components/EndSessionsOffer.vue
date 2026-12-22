<script setup lang="ts">
import { Banner, Button, useI18n } from '@idp/ui'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { SESSIONS, useChange } from '../queries'
import { useAccountStore } from '../store'
import ProblemMessage from './ProblemMessage.vue'

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const store = useAccountStore()

const end = useChange(() => client.endOtherSessions(), [SESSIONS], () => {
  store.offerToEndSessions = false
  store.notice = 'notice.sessionsEnded'
})
</script>

<template>
  <Banner v-if="store.offerToEndSessions" variant="warning" data-testid="end-sessions-offer">
    <p>{{ t('offer.text') }}</p>
    <ProblemMessage :error="end.error.value" />
    <template #actions>
      <Button variant="primary" :loading="end.isPending.value" @click="end.mutate(undefined)">{{ t('offer.endSessions') }}</Button>
      <Button variant="ghost" :disabled="end.isPending.value" @click="store.offerToEndSessions = false">{{ t('offer.notNow') }}</Button>
    </template>
  </Banner>
  <Banner v-if="store.notice" variant="success" data-testid="notice">{{ t(store.notice) }}</Banner>
</template>
