<script setup lang="ts">
import { useI18n } from '@idp/ui'
import { CONSOLE_TEXTS } from '../../i18n'

/** The sales contact as [salesLinkOf] let it through; a web page opens beside the console, a mail link in the mail app. */
defineProps<{ href: string }>()
const { t } = useI18n(CONSOLE_TEXTS)
</script>

<template>
  <a :href="href" :target="href.startsWith('https://') ? '_blank' : undefined" rel="noopener noreferrer" data-testid="sales-contact">
    {{ t('hub.contactSales') }}
  </a>
</template>
