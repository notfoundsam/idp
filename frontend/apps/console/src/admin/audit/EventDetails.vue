<script setup lang="ts">
import type { AuditEntry } from '@idp/api-client'
import { useI18n } from '@idp/ui'
import { computed } from 'vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { codeOf, journalOf } from '../admin'

/** What happened, which opens to the rest of the record: the IP address, the details, and the codes a support request names. */
const props = defineProps<{ entry: AuditEntry; names: ReadonlyMap<string, string> }>()
defineSlots<{ default: () => unknown }>()
const { t } = useI18n(CONSOLE_TEXTS)

/** The settings of a service and their values already have texts on its page. */
const SETTINGS = new Map([
  ['name_id_format', { label: 'service.nameId', values: 'nameId' }],
  ['signed_part', { label: 'service.signedPart', values: 'signedPart' }],
  ['signature_algorithm', { label: 'service.algorithm', values: 'algorithm' }],
  ['attributes', { label: 'service.attributes', values: 'attribute' }],
])

const each = (codes: string, prefix: string) =>
  codes
    .split(',')
    .map((it) => codeOf(t, `${prefix}.${it}`, it))
    .join(', ')

function valueOf(key: string, value: string): string {
  const setting = SETTINGS.get(key)
  if (setting !== undefined) return value === '' ? t('service.noAttributes') : each(value, setting.values)
  switch (key) {
    case 'sp_id':
    case 'group_id':
      return props.names.get(value) ?? value
    case 'factor':
    case 'factors':
      return each(value, 'factor')
    case 'notices':
      return each(value, 'signInChange')
    case 'role':
    case 'from':
    case 'to':
      return codeOf(t, `role.${value}`, value)
    case 'reason':
      return codeOf(t, `reason.${value}`, value)
    case 'mfa_for_users':
    case 'passkey_required':
      return value === 'true' ? t('policy.yes') : t('policy.no')
    default:
      return value
  }
}

const details = computed(() =>
  Object.entries(props.entry.details ?? {}).map(([key, value]) => ({ label: codeOf(t, SETTINGS.get(key)?.label ?? `detail.${key}`, key), value: valueOf(key, value) })),
)
</script>

<template>
  <details class="event">
    <summary class="event__summary" data-testid="audit-action"><slot /></summary>
    <dl class="event__details">
      <div v-if="entry.details === null">
        <dt>{{ t('journal.details') }}</dt>
        <dd data-testid="audit-erased">{{ t('journal.erased') }}</dd>
      </div>
      <template v-else>
        <div>
          <dt>{{ t('journal.address') }}</dt>
          <dd data-testid="audit-ip">{{ entry.ip ?? '—' }}</dd>
        </div>
        <div v-for="detail in details" :key="detail.label" data-testid="audit-detail">
          <dt>{{ detail.label }}</dt>
          <dd>{{ detail.value }}</dd>
        </div>
      </template>
      <div v-if="entry.reference">
        <dt>{{ t('journal.reference') }}</dt>
        <dd><code data-testid="audit-reference">{{ entry.reference }}</code></dd>
      </div>
      <div>
        <dt>{{ t('journal.code') }}</dt>
        <dd><code data-testid="audit-code">{{ entry.action }}</code></dd>
      </div>
      <div v-if="entry.targetId">
        <dt>{{ t('journal.targetId') }}</dt>
        <dd><code>{{ entry.targetId }}</code></dd>
      </div>
    </dl>
    <RouterLink v-if="entry.targetType && entry.targetId" :to="journalOf({ type: entry.targetType, id: entry.targetId })" data-testid="audit-only-target">
      {{ t('journal.onlyThis') }}
    </RouterLink>
  </details>
</template>

<style scoped>
.event__summary {
  cursor: pointer;
}

.event__details {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: var(--space-3) 0;
}

.event__details dt {
  color: var(--color-text-muted);
  font-size: var(--text-xs);
}

.event__details dd {
  margin: 0;
  overflow-wrap: anywhere;
}
</style>
