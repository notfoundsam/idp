<script setup lang="ts">
import type { Entitlements } from '@idp/api-client'
import { Badge, useI18n } from '@idp/ui'
import { CONSOLE_TEXTS } from '../../i18n'

defineProps<{ plan: Entitlements['plan'] }>()
const { t } = useI18n(CONSOLE_TEXTS)
</script>

<template>
  <Badge :variant="plan === 'HUB' ? 'hub' : 'neutral'">{{ t(`plan.${plan}` as const) }}</Badge>
</template>
