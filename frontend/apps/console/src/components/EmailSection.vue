<script setup lang="ts">
import { Banner, Button, Field, Section, useI18n } from '@idp/ui'
import { computed, ref } from 'vue'
import { hasStatus } from '../admin/admin'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { useChange, useSessions } from '../queries'
import ProblemMessage from './ProblemMessage.vue'

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const sessions = useSessions()
const lacksEmail = computed(() => sessions.data.value?.email === null)

const email = ref('')
const sentTo = ref<string | null>(null)

const request = useChange(
  async (address: string) => {
    await client.requestEmailChange(address)
    return address
  },
  [],
  (address) => {
    sentTo.value = address
  },
)

function submit() {
  sentTo.value = null
  request.mutate(email.value.trim())
}
</script>

<template>
  <Section v-if="lacksEmail" anchor="email" :title="t('email.title')" :description="t('email.description')">
    <form class="console-form email-form" data-testid="email-form" @submit.prevent="submit">
      <Field
        id="new-email"
        v-model="email"
        :label="t('email.label')"
        :hint="t('email.consequence')"
        name="new-email"
        type="email"
        autocomplete="email"
        required
      />
      <Banner v-if="hasStatus(request.error.value, 409)" variant="danger">{{ t('email.managed') }}</Banner>
      <ProblemMessage v-else :error="request.error.value" :rejected="t('problem.emailRefused')" />
      <Banner v-if="sentTo !== null" variant="success" data-testid="email-requested">{{ t('email.sent', { email: sentTo }) }}</Banner>
      <div class="console-actions">
        <Button type="submit" :loading="request.isPending.value">{{ t('email.submit') }}</Button>
      </div>
    </form>
  </Section>
</template>

<style scoped>
.email-form {
  max-width: 28rem;
  overflow-wrap: anywhere;
}
</style>
