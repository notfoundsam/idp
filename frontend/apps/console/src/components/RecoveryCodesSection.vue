<script setup lang="ts">
import type { Factors } from '@idp/api-client'
import { Button, ConfirmDialog, Section, useI18n } from '@idp/ui'
import { computed, nextTick, ref, useTemplateRef, watch } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { FACTORS, useChange } from '../queries'
import { useAccountStore } from '../store'
import EndSessionsOffer from './EndSessionsOffer.vue'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{ factors: Factors }>()

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const store = useAccountStore()
const secondFactor = computed(() => props.factors.totp || props.factors.passkeys.length > 0)

/** The question closes as soon as the codes are there, so they never wait behind it for the factors to be read anew. */
const confirming = ref(false)
let renewed = false
const renew = useChange(() => client.renewRecoveryCodes(), [FACTORS], (result) => {
  confirming.value = false
  renewed = true
  store.factorChanged('recoveryCodes', result.recoveryCodes)
})

/** The codes opened from a question that is gone, so closing them gives the focus back to the button behind both. */
const button = useTemplateRef<{ $el: HTMLElement }>('button')
watch(
  () => store.recoveryCodes.length,
  async (shown) => {
    if (shown > 0 || !renewed) return
    renewed = false
    await nextTick()
    button.value?.$el.focus()
  },
)
</script>

<template>
  <Section anchor="recovery-codes" :title="t('recovery.title')" :description="t('recovery.description')">
    <template v-if="secondFactor">
      <p data-testid="recovery-codes-left">{{ t('recovery.left', { count: factors.recoveryCodesLeft }) }}</p>
      <div v-if="factors.recoveryCodesLeft > 0" class="console-actions">
        <ConfirmDialog
          v-model:open="confirming"
          :title="t('recovery.renewTitle')"
          :confirm-label="t('recovery.renewConfirm')"
          :action="() => renew.mutateAsync(undefined)"
        >
          <template #trigger>
            <Button ref="button">{{ t('recovery.renew') }}</Button>
          </template>
          <p>{{ t('recovery.renewConsequence') }}</p>
          <template #error="{ error }">
            <ProblemMessage :error="error" />
          </template>
        </ConfirmDialog>
      </div>
      <template v-else>
        <ProblemMessage :error="renew.error.value" />
        <div class="console-actions">
          <Button ref="button" :loading="renew.isPending.value" @click="renew.mutate(undefined)">{{ t('recovery.renew') }}</Button>
        </div>
      </template>
    </template>
    <p v-else class="console-muted">{{ t('recovery.needsFactor') }}</p>
    <EndSessionsOffer factor="recoveryCodes" />
  </Section>
</template>
