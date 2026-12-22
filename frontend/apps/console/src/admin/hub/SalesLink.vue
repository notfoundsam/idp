<script setup lang="ts">
import { Button, useI18n } from '@idp/ui'
import { computed } from 'vue'
import { CONSOLE_TEXTS } from '../../i18n'

/** The sales contact as [salesLinkOf] let it through; a web page opens beside the console, a mail link in the mail app. */
const props = defineProps<{
  href: string
  /** Shows it as the primary action, such as the one of a dialog. */
  button?: boolean
}>()
const { t } = useI18n(CONSOLE_TEXTS)
const target = computed(() => (props.href.startsWith('https://') ? '_blank' : undefined))
</script>

<template>
  <Button v-if="button" variant="primary" :href="href" :target="target" rel="noopener noreferrer" data-testid="sales-contact">
    {{ t('hub.contactSales') }}
  </Button>
  <a v-else :href="href" :target="target" rel="noopener noreferrer" data-testid="sales-contact">{{ t('hub.contactSales') }}</a>
</template>
