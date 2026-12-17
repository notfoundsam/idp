<script setup lang="ts">
import { UI_TEXTS, useI18n } from './i18n'

defineProps<{ codes: readonly string[] }>()
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <p>{{ t('recoveryCodes.advice') }}</p>
  <ol data-testid="recovery-codes">
    <li v-for="code in codes" :key="code">
      <code>{{ code }}</code>
    </li>
  </ol>
</template>
