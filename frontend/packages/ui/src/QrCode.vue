<script setup lang="ts">
import { computed } from 'vue'
import { UI_TEXTS, useI18n } from './i18n'
import { qrModules } from './qr'

/** [label] says what the code holds, a key for an authenticator app when left out. */
const props = defineProps<{ value: string; label?: string }>()

const { t } = useI18n(UI_TEXTS)
const code = computed(() => qrModules(props.value))
</script>

<template>
  <svg
    :viewBox="`0 0 ${code.size} ${code.size}`"
    width="200"
    height="200"
    role="img"
    :aria-label="label ?? t('qrCode.label')"
    shape-rendering="crispEdges"
    data-testid="qr-code"
  >
    <rect :width="code.size" :height="code.size" fill="#fff" />
    <path :d="code.path" fill="#000" />
  </svg>
</template>
