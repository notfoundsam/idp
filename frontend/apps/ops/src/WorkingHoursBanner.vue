<script setup lang="ts">
import type { OpsSession } from '@idp/api-client'
import { Banner } from '@idp/ui'
import { timeInZoneOf, workingHoursOf } from './format'

defineProps<{ hours: OpsSession['workingHours'] }>()
</script>

<template>
  <Banner variant="warning" title="Outside the working hours" data-testid="working-hours-closed">
    <p>
      Submitting and approving open again at <strong data-testid="next-opening">{{ timeInZoneOf(hours.nextOpening, hours.zone) }}</strong>.
      Vetoing, rejecting and withdrawing work at any time.
    </p>
    <p class="hours">Working hours: {{ workingHoursOf(hours) }}</p>
  </Banner>
</template>

<style scoped>
.hours {
  margin-top: var(--space-1);
  font-size: var(--text-sm);
}
</style>
