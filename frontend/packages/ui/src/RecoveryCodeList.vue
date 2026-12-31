<script setup lang="ts">
import { ref } from 'vue'
import Button from './components/Button.vue'
import { UI_TEXTS, useI18n } from './i18n'

const props = defineProps<{ codes: readonly string[] }>()
const { t } = useI18n(UI_TEXTS)
const copied = ref<boolean | null>(null)

async function copy() {
  try {
    await window.navigator.clipboard.writeText(props.codes.join('\n'))
    copied.value = true
  } catch {
    copied.value = false
  }
}
</script>

<template>
  <p>{{ t('recoveryCodes.advice') }}</p>
  <ol class="recovery-codes" data-testid="recovery-codes">
    <li v-for="code in codes" :key="code">
      <code>{{ code }}</code>
    </li>
  </ol>
  <div class="recovery-copy">
    <Button @click="copy">{{ t('recoveryCodes.copy') }}</Button>
    <p role="status" class="recovery-copy__result">
      <template v-if="copied !== null">{{ copied ? t('recoveryCodes.copied') : t('recoveryCodes.notCopied') }}</template>
    </p>
  </div>
</template>

<style scoped>
.recovery-codes {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: var(--space-3) var(--space-4) var(--space-3) var(--space-8);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
}

.recovery-codes code {
  font-size: var(--text-sm);
  overflow-wrap: anywhere;
}

.recovery-copy {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2) var(--space-3);
}

.recovery-copy__result {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}
</style>
