<script setup lang="ts">
import { Dialog, useI18n } from '@idp/ui'
import { computed } from 'vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { salesLinkOf, useEntitlements, type Explanation } from '../entitlements'
import HubBadge from './HubBadge.vue'

const props = defineProps<{ reason: Explanation }>()
const open = defineModel<boolean>('open', { default: false })
defineSlots<{ trigger?: () => unknown }>()

const { t } = useI18n(CONSOLE_TEXTS)
const entitlements = useEntitlements()
const plan = computed(() => entitlements.data.value?.plan)
const sales = computed(() => salesLinkOf(entitlements.data.value?.salesContact))

const title = computed(() => {
  switch (props.reason) {
    case 'user-limit':
      return t('hub.limitTitle')
    case 'feature-required':
      return t('hub.available')
    default:
      return t(`hub.name.${props.reason}` as const)
  }
})

/** On HUB the limit is one the operator set for the organisation, so Hub itself is no way out there. */
const texts = computed(() => {
  switch (props.reason) {
    case 'user-limit':
      return [plan.value === undefined ? t('problem.usersFull') : t(`hub.limit.${plan.value}` as const)]
    case 'feature-required':
      return [t('hub.refused')]
    default:
      return [t(`hub.feature.${props.reason}` as const), t('hub.partOf')]
  }
})
</script>

<template>
  <Dialog v-model:open="open" :title="title">
    <template v-if="$slots.trigger" #trigger><slot name="trigger" /></template>
    <div class="hub-explanation" data-testid="hub-explanation">
      <HubBadge v-if="reason !== 'user-limit'" />
      <p v-for="text in texts" :key="text">{{ text }}</p>
    </div>
    <template v-if="sales" #actions>
      <a
        class="hub-explanation__sales"
        :href="sales"
        :target="sales.startsWith('https://') ? '_blank' : undefined"
        rel="noopener noreferrer"
        data-testid="sales-contact"
      >
        {{ t('hub.contactSales') }}
      </a>
    </template>
  </Dialog>
</template>

<style scoped>
.hub-explanation {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-3);
}

.hub-explanation__sales {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: var(--target-min);
  padding: var(--space-2) var(--space-4);
  border-radius: var(--radius-sm);
  background: var(--color-accent);
  color: var(--color-on-accent);
  font-weight: var(--weight-medium);
  text-decoration: none;
}

.hub-explanation__sales:hover {
  background: var(--color-accent-hover);
}
</style>
