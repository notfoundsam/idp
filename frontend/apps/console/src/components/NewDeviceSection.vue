<script setup lang="ts">
import type { DeviceCode } from '@idp/api-client'
import { Button, QrCode, Section, useI18n } from '@idp/ui'
import { useQueryClient } from '@tanstack/vue-query'
import { ref } from 'vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { FACTORS, useChange } from '../queries'
import ProblemMessage from './ProblemMessage.vue'

const { t, d } = useI18n(CONSOLE_TEXTS)
const { client, browser } = useConsole()
const queries = useQueryClient()
const issued = ref<DeviceCode | null>(null)
const address = `${browser.host}/add-device`

const issue = useChange(() => client.issueDeviceCode(), [], (code) => {
  issued.value = code
})

/** The new device registered its passkey elsewhere, so nothing here has told the list of passkeys. */
function done() {
  issued.value = null
  return queries.invalidateQueries({ queryKey: FACTORS })
}
</script>

<template>
  <Section anchor="new-device" :title="t('newDevice.title')" :description="t('newDevice.description')">
    <div v-if="issued" class="new-device" data-testid="new-device">
      <p>{{ t('newDevice.scan') }}</p>
      <QrCode class="new-device__qr" :value="`https://${address}#token=${issued.token}`" :label="t('newDevice.qrCode')" />
      <p>{{ t('newDevice.type', { address }) }}</p>
      <p><code class="new-device__code" data-testid="device-code">{{ issued.code }}</code></p>
      <p class="console-muted">{{ t('newDevice.code', { date: d(issued.expiresAt) }) }}</p>
      <div class="console-actions">
        <Button variant="primary" @click="done">{{ t('newDevice.done') }}</Button>
      </div>
    </div>
    <template v-else>
      <ProblemMessage :error="issue.error.value" />
      <div class="console-actions">
        <Button :loading="issue.isPending.value" @click="issue.mutate(undefined)">{{ t('newDevice.add') }}</Button>
      </div>
    </template>
  </Section>
</template>

<style scoped>
.new-device {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  overflow-wrap: anywhere;
}

.new-device__qr {
  align-self: flex-start;
  max-width: 100%;
  height: auto;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.new-device__code {
  font-size: var(--text-xl);
  font-weight: var(--weight-medium);
  white-space: nowrap;
}
</style>
