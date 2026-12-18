<script setup lang="ts">
import type { Factors } from '@idp/api-client'
import { Button, Section, useI18n } from '@idp/ui'
import { computed } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { FACTORS, useChange } from '../queries'
import { useAccountStore } from '../store'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{ factors: Factors }>()

const { t } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const store = useAccountStore()
const secondFactor = computed(() => props.factors.totp || props.factors.passkeys.length > 0)

const renew = useChange(() => client.renewRecoveryCodes(), [FACTORS], (result) => store.factorChanged(result.recoveryCodes))
</script>

<template>
  <Section :title="t('recovery.title')" :description="t('recovery.description')">
    <template v-if="secondFactor">
      <p data-testid="recovery-codes-left">{{ t('recovery.left', { count: factors.recoveryCodesLeft }) }}</p>
      <ProblemMessage :error="renew.error.value" />
      <div class="console-actions">
        <Button :loading="renew.isPending.value" @click="renew.mutate(undefined)">{{ t('recovery.renew') }}</Button>
      </div>
    </template>
    <p v-else class="console-muted">{{ t('recovery.needsFactor') }}</p>
  </Section>
</template>
