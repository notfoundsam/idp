<script setup lang="ts">
import type { Role, UserStatus } from '@idp/api-client'
import { Badge, useI18n } from '@idp/ui'
import { CONSOLE_TEXTS } from '../../i18n'
import { roleOf, statusBadgeOf, statusOf } from '../admin'

/** The role and the status of a user in a list, then what the slot adds, such as a link to the card. */
defineProps<{ role: Role; status: UserStatus }>()
const { t } = useI18n(CONSOLE_TEXTS)
</script>

<template>
  <span class="user-marks">
    <Badge>{{ roleOf(t, role) }}</Badge>
    <Badge :variant="statusBadgeOf(status)">{{ statusOf(t, status) }}</Badge>
    <slot />
  </span>
</template>

<style scoped>
.user-marks {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
</style>
