<script setup lang="ts">
import type { AuditEntry } from '@idp/api-client'
import { useI18n } from '@idp/ui'
import { CONSOLE_TEXTS } from '../../i18n'
import { actorOf } from '../admin'

/** Who acted, with a link to a user who is still here. */
defineProps<{ entry: AuditEntry }>()
const { t } = useI18n(CONSOLE_TEXTS)
</script>

<template>
  <RouterLink v-if="entry.actorType === 'USER' && entry.actorId && entry.actorName" :to="{ name: 'user', params: { id: entry.actorId } }">
    {{ entry.actorName }}
  </RouterLink>
  <template v-else>{{ actorOf(t, entry) }}</template>
</template>
