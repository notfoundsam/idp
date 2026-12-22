<script setup lang="ts">
import { computed } from 'vue'
import { UI_TEXTS, useI18n } from './i18n'
import { grouped, otpauthUri } from './otpauth'
import QrCode from './QrCode.vue'

/** The new key of an authenticator app in the three ways to take it: the QR code, the key to type in and a link for this device. */
const props = defineProps<{ secret: string; host: string; account: string | null }>()

const { t } = useI18n(UI_TEXTS)
const uri = computed(() => otpauthUri(props.secret, props.host, props.account))
</script>

<template>
  <p>{{ t('totpSetup.scan') }}</p>
  <QrCode class="totp-setup__qr" :value="uri" />
  <p class="totp-setup__key">
    <span class="totp-setup__key-label">{{ t('totpSetup.key') }}</span>
    <code data-testid="totp-secret">{{ grouped(secret) }}</code>
  </p>
  <p><a :href="uri">{{ t('totpSetup.openApp') }}</a></p>
</template>

<style scoped>
.totp-setup__qr {
  align-self: flex-start;
  max-width: 100%;
  height: auto;
  padding: var(--space-2);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: var(--color-surface);
}

.totp-setup__key {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
}

.totp-setup__key-label {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.totp-setup__key code {
  font-size: var(--text-base);
  letter-spacing: 0.05em;
  overflow-wrap: anywhere;
}
</style>
