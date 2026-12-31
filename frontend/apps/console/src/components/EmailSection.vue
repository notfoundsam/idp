<script setup lang="ts">
import { Banner, Button, Field, Section, useI18n } from '@idp/ui'
import { useMutation } from '@tanstack/vue-query'
import { computed, ref } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { useSessions } from '../queries'
import ProblemMessage from './ProblemMessage.vue'

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const sessions = useSessions()
const lacksEmail = computed(() => sessions.data.value?.email === null)

const email = ref('')
const request = useMutation({ mutationFn: (address: string) => client.requestEmailChange(address) })
</script>

<template>
  <Section v-if="lacksEmail" anchor="email" :title="t('email.title')" :description="t('email.description')">
    <form class="console-form email-form" data-testid="email-form" @submit.prevent="request.mutate(email.trim())">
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
      <ProblemMessage :error="request.error.value" :rejected="t('problem.emailRefused')" :conflict="t('email.managed')" />
      <Banner v-if="request.isSuccess.value" variant="success" data-testid="email-requested">
        {{ t('email.sent', { email: request.variables.value ?? '' }) }}
      </Banner>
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
