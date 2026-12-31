<script setup lang="ts">
import type { AccessLink } from '@idp/api-client'
import { Banner, Button, Dialog, QrCode, useI18n } from '@idp/ui'
import { computed, ref } from 'vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'

/** Shows a link once. [held] tells that the admin tried to leave before closing it. */
const props = defineProps<{ kind: 'activation' | 'reset'; link: AccessLink; held: boolean }>()
const emit = defineEmits<{ done: [] }>()
const { t, d } = useI18n(CONSOLE_TEXTS)
const { browser } = useConsole()

const user = computed(() => (props.link.name === null ? props.link.username : `${props.link.name} (${props.link.username})`))
const address = computed(() => {
  const page = props.kind === 'activation' ? 'invite' : 'reset-password'
  return `https://${browser.host}/${page}#${new URLSearchParams({ token: props.link.token, login: props.link.username }).toString()}`
})

const copied = ref<boolean | null>(null)
async function copy() {
  try {
    await window.navigator.clipboard.writeText(address.value)
    copied.value = true
  } catch {
    copied.value = false
  }
}
</script>

<template>
  <Dialog :open="true" :title="t('link.title', { user })" persistent>
    <p>{{ kind === 'activation' ? t('link.scanActivation') : t('link.scanReset') }}</p>
    <QrCode class="access-link__qr" :value="address" :label="t('link.qrCode', { user })" />
    <p data-testid="link-expires">{{ t(kind === 'activation' ? 'link.expiresActivation' : 'link.expiresReset', { date: d(link.expiresAt) }) }}</p>
    <div class="access-link__copy">
      <Button @click="copy">{{ t('link.copy') }}</Button>
      <p role="status" class="access-link__result">
        <template v-if="copied !== null">{{ copied ? t('link.copied') : t('link.notCopied') }}</template>
      </p>
    </div>
    <code v-if="copied === false" class="access-link__address" data-testid="link-address">{{ address }}</code>
    <Banner v-if="held" variant="warning" data-testid="link-held">{{ t('link.once') }}</Banner>
    <p v-else class="console-muted">{{ t('link.once') }}</p>
    <template #actions>
      <Button variant="primary" @click="emit('done')">{{ t('link.done') }}</Button>
    </template>
  </Dialog>
</template>

<style scoped>
.access-link__qr {
  align-self: center;
  width: 100%;
  max-width: 16rem;
  height: auto;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.access-link__copy {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2) var(--space-3);
}

.access-link__result {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.access-link__address {
  font-size: var(--text-sm);
  overflow-wrap: anywhere;
}
</style>
