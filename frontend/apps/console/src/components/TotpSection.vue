<script setup lang="ts">
import type { Factors } from '@idp/api-client'
import { Button, Field, Section, TotpSetup, useI18n } from '@idp/ui'
import { CircleCheck } from '@lucide/vue'
import { ref } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { FACTORS, useChange } from '../queries'
import { useAccountStore } from '../store'
import EndSessionsOffer from './EndSessionsOffer.vue'
import ProblemMessage from './ProblemMessage.vue'

defineProps<{
  factors: Factors
  login: string | null
}>()

const { t } = useI18n(CONSOLE_TEXTS)
const { client, browser } = useConsole()
const store = useAccountStore()
const secret = ref<string | null>(null)
const code = ref('')

const begin = useChange(() => client.beginTotp(), [], (setup) => {
  secret.value = setup.secret
  code.value = ''
})
const confirm = useChange((entered: string) => client.confirmTotp(entered), [FACTORS], (result) => {
  secret.value = null
  store.factorChanged('totp', result.recoveryCodes)
})
const remove = useChange(() => client.removeTotp(), [FACTORS], () => store.factorChanged('totp'))

function cancel() {
  secret.value = null
  confirm.reset()
}
</script>

<template>
  <Section anchor="authenticator" :title="t('totp.title')" :description="t('totp.description')">
    <template v-if="factors.totp">
      <p class="factor-status">
        <CircleCheck class="factor-status__on" :size="20" aria-hidden="true" />
        <span data-testid="totp-status">{{ t('totp.on') }}</span>
      </p>
      <ProblemMessage :error="remove.error.value" :rejected="t('problem.factorRequired')" />
      <div class="console-actions">
        <Button :loading="remove.isPending.value" @click="remove.mutate(undefined)">{{ t('totp.remove') }}</Button>
      </div>
    </template>
    <form v-else-if="secret" class="console-form totp-form" data-testid="totp-form" @submit.prevent="confirm.mutate(code.trim())">
      <TotpSetup :secret="secret" :host="browser.host" :account="login" />
      <Field
        id="totp"
        v-model="code"
        :label="t('totp.code')"
        name="totp"
        type="text"
        inputmode="numeric"
        autocomplete="one-time-code"
        pattern="[0-9 ]*"
        required
      />
      <ProblemMessage :error="confirm.error.value" :rejected="t('problem.codeRefused')" />
      <div class="console-actions">
        <Button type="submit" variant="primary" :loading="confirm.isPending.value">{{ t('totp.confirm') }}</Button>
        <Button variant="ghost" :disabled="confirm.isPending.value" @click="cancel">{{ t('totp.cancel') }}</Button>
      </div>
    </form>
    <template v-else>
      <p class="factor-status console-muted" data-testid="totp-status">{{ t('totp.off') }}</p>
      <ProblemMessage :error="begin.error.value" />
      <div class="console-actions">
        <Button variant="primary" :loading="begin.isPending.value" @click="begin.mutate(undefined)">{{ t('totp.setUp') }}</Button>
      </div>
    </template>
    <EndSessionsOffer factor="totp" />
  </Section>
</template>

<style scoped>
.factor-status {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.factor-status__on {
  flex: none;
  color: var(--color-success);
}

.totp-form {
  max-width: 28rem;
}
</style>
