<script setup lang="ts">
import { Button } from '@idp/ui'
import { ref } from 'vue'
import type { Explanation } from '../entitlements'
import HubBadge from './HubBadge.vue'
import HubExplanation from './HubExplanation.vue'

/** An action the plan lacks: it never calls the API, it tells what the action needs instead. */
withDefaults(defineProps<{ label: string; reason: Explanation; variant?: 'primary' | 'secondary'; block?: boolean }>(), {
  variant: 'secondary',
  block: false,
})
const open = ref(false)
</script>

<template>
  <HubExplanation v-model:open="open" :reason="reason">
    <template #trigger>
      <Button :variant="variant" :block="block" data-testid="hub-action">
        {{ label }}
        <HubBadge v-if="reason !== 'user-limit'" />
      </Button>
    </template>
  </HubExplanation>
</template>
