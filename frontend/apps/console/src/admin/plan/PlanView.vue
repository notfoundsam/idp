<script setup lang="ts">
import { Badge, Meter, PageHeader, Section, useI18n } from '@idp/ui'
import { computed } from 'vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { salesLinkOf, SHOWN_FEATURES, useEntitlements } from '../entitlements'
import HubBadge from '../hub/HubBadge.vue'

const { t } = useI18n(CONSOLE_TEXTS)
const entitlements = useEntitlements()
const features = computed(() => {
  const read = entitlements.data.value
  if (read === undefined) return []
  return SHOWN_FEATURES.map((feature) => ({ feature, included: read.features.includes(feature) }))
})
const sales = computed(() => salesLinkOf(entitlements.data.value?.salesContact))
</script>

<template>
  <PageHeader :title="t('plan.title')" :description="t('plan.description')" />
  <template v-if="entitlements.data.value">
    <Section :title="t('plan.current')">
      <p data-testid="plan-name">
        <Badge :variant="entitlements.data.value.plan === 'HUB' ? 'hub' : 'neutral'">{{ t(`plan.${entitlements.data.value.plan}` as const) }}</Badge>
      </p>
    </Section>

    <Section :title="t('plan.features')">
      <ul class="plan__features">
        <li v-for="{ feature, included } in features" :key="feature" class="plan__feature" data-testid="plan-feature" :data-feature="feature">
          <div class="plan__feature-text">
            <span class="plan__feature-name">{{ t(`hub.name.${feature}` as const) }}</span>
            <span class="console-muted">{{ t(`hub.feature.${feature}` as const) }}</span>
          </div>
          <Badge v-if="included" variant="success" data-testid="plan-included">{{ t('plan.included') }}</Badge>
          <HubBadge v-else>{{ t('plan.inHub') }}</HubBadge>
        </li>
      </ul>
    </Section>

    <Section :title="t('plan.limits')">
      <Meter
        :label="t('plan.users')"
        :used="entitlements.data.value.usage.MAX_USERS"
        :limit="entitlements.data.value.limits.MAX_USERS"
        data-testid="plan-users"
      />
      <p class="console-muted">{{ t('plan.usersHint') }}</p>
    </Section>

    <Section v-if="sales" :title="t('plan.sales')" :description="t('plan.salesDescription')">
      <p>
        <a :href="sales" :target="sales.startsWith('https://') ? '_blank' : undefined" rel="noopener noreferrer" data-testid="sales-contact">
          {{ t('hub.contactSales') }}
        </a>
      </p>
    </Section>
  </template>
</template>

<style scoped>
.plan__features {
  display: flex;
  flex-direction: column;
  padding: 0;
  list-style: none;
}

.plan__feature {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-3) 0;
  border-top: 1px solid var(--color-border);
}

.plan__feature:first-child {
  padding-top: 0;
  border-top: 0;
}

.plan__feature-text {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.plan__feature-name {
  font-weight: var(--weight-medium);
}
</style>
