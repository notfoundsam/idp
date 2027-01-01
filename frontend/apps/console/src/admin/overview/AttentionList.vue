<script setup lang="ts">
import type { Overview } from '@idp/api-client'
import { Section, useI18n } from '@idp/ui'
import { CircleCheck, TriangleAlert } from '@lucide/vue'
import { computed } from 'vue'
import type { RouteLocationRaw } from 'vue-router'
import { CONSOLE_TEXTS } from '../../i18n'
import { useEntitlements } from '../entitlements'
import { firstSteps } from './steps'

/** What waits for an admin, the most urgent first, each with the page that settles it. */
const props = defineProps<{ overview: Overview }>()
const { t, d } = useI18n(CONSOLE_TEXTS)
const entitlements = useEntitlements()

/** From this share of the limit on, an admin has time to raise it before an invitation is refused. */
const NEARLY_FULL = 0.9

interface Item {
  readonly key: string
  readonly text: string
  readonly to: RouteLocationRaw
}

const items = computed<Item[]>(() => {
  const { users, awaitingLink, activeAdmins, expiringTokens, failingServices, rotationStarted } = props.overview
  const plan = entitlements.data.value
  const found: Item[] = failingServices.map(({ id, name }) => ({
    key: `service-${id}`,
    text: t('overview.failingService', { name }),
    to: { name: 'provisioning', params: { id } },
  }))
  for (const { id, name, expiresAt } of expiringTokens) {
    const ended = new Date(expiresAt) <= new Date()
    const values = { name, date: d(expiresAt, { dateStyle: 'medium' }) }
    found.push({ key: `token-${id}`, text: ended ? t('overview.tokenEnded', values) : t('overview.tokenEnds', values), to: { name: 'directory' } })
  }
  const limit = plan?.limits.MAX_USERS ?? null
  if (plan !== undefined && limit !== null && plan.usage.MAX_USERS >= limit * NEARLY_FULL) {
    const values = { used: plan.usage.MAX_USERS, limit }
    found.push({
      key: 'limit',
      text: plan.usage.MAX_USERS >= limit ? t('overview.limitReached', values) : t('overview.limitNear', values),
      to: { name: 'plan' },
    })
  }
  if (rotationStarted) found.push({ key: 'rotation', text: t('overview.rotation'), to: { name: 'signing-keys' } })
  // A new organisation is told to invite people first, and only a plan that lets it name admins can follow the advice.
  if (activeAdmins === 1 && plan?.features.includes('CONSOLE_USERS') && firstSteps(props.overview, plan).length === 0) {
    found.push({ key: 'admin', text: t('overview.onlyAdmin'), to: { name: 'users' } })
  }
  if (awaitingLink > 0) found.push({ key: 'awaiting-link', text: t('overview.awaitingLink', { count: awaitingLink }), to: { name: 'links' } })
  const invited = users.INVITED - awaitingLink
  if (invited > 0) {
    found.push({ key: 'invited', text: t('overview.invited', { count: invited }), to: { name: 'users', query: { status: 'INVITED' } } })
  }
  return found
})
</script>

<template>
  <Section :title="t('overview.attention')">
    <ul v-if="items.length > 0" class="attention">
      <li v-for="item in items" :key="item.key" class="attention__item" data-testid="attention">
        <TriangleAlert :size="20" class="attention__icon" aria-hidden="true" />
        <RouterLink :to="item.to">{{ item.text }}</RouterLink>
      </li>
    </ul>
    <p v-else class="attention__item" data-testid="no-attention">
      <CircleCheck :size="20" class="attention__icon attention__icon--fine" aria-hidden="true" />
      {{ t('overview.nothing') }}
    </p>
  </Section>
</template>

<style scoped>
.attention {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: 0;
  list-style: none;
}

.attention__item {
  display: flex;
  gap: var(--space-3);
}

.attention__icon {
  flex: none;
  margin-top: var(--space-0-5);
  color: var(--color-warning);
}

.attention__icon--fine {
  color: var(--color-success);
}
</style>
