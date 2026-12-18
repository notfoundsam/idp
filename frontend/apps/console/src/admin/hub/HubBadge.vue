<script setup lang="ts">
import { Badge, useI18n } from '@idp/ui'
import { Sparkles } from '@lucide/vue'
import { CONSOLE_TEXTS } from '../../i18n'

const { t } = useI18n(CONSOLE_TEXTS)
</script>

<template>
  <Badge variant="hub" data-testid="hub-badge">
    <Sparkles :size="12" aria-hidden="true" />
    <slot>{{ t('hub.badge') }}</slot>
  </Badge>
</template>
