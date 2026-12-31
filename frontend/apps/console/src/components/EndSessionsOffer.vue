<script setup lang="ts">
import { Banner, Button, useI18n } from '@idp/ui'
import { nextTick, useTemplateRef, watch } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { SESSIONS, useChange } from '../queries'
import { useAccountStore, type ChangedFactor } from '../store'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{ factor: ChangedFactor }>()

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const store = useAccountStore()

const end = useChange(() => client.endOtherSessions(), [SESSIONS], () => {
  store.sessionsEnded = true
})

/** The offer stands below the button that brought it, so on a long page it may appear under the edge of the screen. */
const offer = useTemplateRef<{ $el: HTMLElement }>('offer')
watch(
  () => store.changedFactor === props.factor && !store.sessionsEnded,
  async (offered) => {
    if (!offered) return
    await nextTick()
    offer.value?.$el.scrollIntoView({ block: 'nearest' })
  },
)
</script>

<template>
  <template v-if="store.changedFactor === factor">
    <Banner v-if="!store.sessionsEnded" ref="offer" variant="warning" data-testid="end-sessions-offer">
      <p>{{ factor === 'recoveryCodes' ? t('offer.codesText') : t('offer.text') }}</p>
      <ProblemMessage :error="end.error.value" />
      <template #actions>
        <Button variant="primary" :loading="end.isPending.value" @click="end.mutate(undefined)">{{ t('offer.endSessions') }}</Button>
        <Button variant="ghost" :disabled="end.isPending.value" @click="store.changedFactor = null">{{ t('offer.notNow') }}</Button>
      </template>
    </Banner>
    <Banner v-else variant="success" data-testid="notice">{{ t('notice.sessionsEnded') }}</Banner>
  </template>
</template>
