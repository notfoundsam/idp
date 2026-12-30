<script setup lang="ts">
import type { Overview } from '@idp/api-client'
import { Section, useI18n } from '@idp/ui'
import { Circle, CircleCheck } from '@lucide/vue'
import { computed } from 'vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { useEntitlements } from '../entitlements'
import { firstSteps } from './steps'

const props = defineProps<{ overview: Overview }>()
const { t } = useI18n(CONSOLE_TEXTS)
const entitlements = useEntitlements()
const steps = computed(() => firstSteps(props.overview, entitlements.data.value))
</script>

<template>
  <Section v-if="steps.length > 0" :title="t('overview.steps')" :description="t('overview.stepsDescription')">
    <ol class="steps">
      <li v-for="{ step, page, done } in steps" :key="step" class="steps__item" data-testid="first-step" :data-done="String(done)">
        <component :is="done ? CircleCheck : Circle" :size="20" class="steps__icon" :class="{ 'steps__icon--done': done }" aria-hidden="true" />
        <div>
          <span v-if="done">{{ t(`overview.step.${step}` as const) }} <span class="console-muted">({{ t('overview.stepDone') }})</span></span>
          <RouterLink v-else :to="{ name: page }">{{ t(`overview.step.${step}` as const) }}</RouterLink>
          <p class="console-muted steps__why">{{ t(`overview.stepWhy.${step}` as const) }}</p>
        </div>
      </li>
    </ol>
  </Section>
</template>

<style scoped>
.steps {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  padding: 0;
  list-style: none;
}

.steps__item {
  display: flex;
  gap: var(--space-3);
}

.steps__icon {
  flex: none;
  margin-top: var(--space-0-5);
  color: var(--color-text-subtle);
}

.steps__icon--done {
  color: var(--color-success);
}

.steps__why {
  font-size: var(--text-sm);
}
</style>
