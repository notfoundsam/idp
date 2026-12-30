<script setup lang="ts">
import type { AuditEntry, AuditTargetType } from '@idp/api-client'
import { useI18n } from '@idp/ui'
import { computed } from 'vue'
import type { RouteLocationRaw } from 'vue-router'
import { CONSOLE_TEXTS } from '../../i18n'
import { targetTypeOf } from '../admin'

/** What a record is about, by its name, with a link to its page while it exists. */
const props = defineProps<{ entry: AuditEntry; names: ReadonlyMap<string, string> }>()
const { t } = useI18n(CONSOLE_TEXTS)

const PAGES = new Map<AuditTargetType, string>([
  ['USER', 'user'],
  ['GROUP', 'group'],
  ['SERVICE_PROVIDER', 'service-provider'],
])

const target = computed<{ text: string; to?: RouteLocationRaw } | null>(() => {
  const { targetType: type, targetId: id, actorType, actorId } = props.entry
  if (type === null || id === null) return null
  if (type === 'USER' && actorType === 'USER' && actorId === id) return { text: t('actor.self') }
  const name = props.names.get(id)
  const page = PAGES.get(type)
  if (page === undefined) return { text: name === undefined ? targetTypeOf(t, type) : `${targetTypeOf(t, type)}: ${name}` }
  return name === undefined ? { text: t('journal.gone', { type: targetTypeOf(t, type) }) } : { text: name, to: { name: page, params: { id } } }
})
</script>

<template>
  <span data-testid="audit-target">
    <RouterLink v-if="target?.to" :to="target.to">{{ target.text }}</RouterLink>
    <template v-else>{{ target?.text ?? '—' }}</template>
  </span>
</template>
