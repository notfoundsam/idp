<script setup lang="ts">
import type { OpsOperatorChangeStatus, OpsRequestStatus } from '@idp/api-client'
import { useOps } from '../context'
import { timeInZoneOf, timeOf, whoOf } from '../format'

/** Rows of a description list: when a request or an operator change takes or took effect, who vetoed it and why, why it failed. */
defineProps<{
  item: {
    status: OpsRequestStatus | OpsOperatorChangeStatus
    effectiveAt: string | null
    vetoedBy: string | null
    vetoedByName: string | null
    vetoedAt: string | null
    vetoReason: string | null
    failure: string | null
  }
  prefix: 'request' | 'change'
}>()

const { session } = useOps()
</script>

<template>
  <div v-if="item.effectiveAt !== null">
    <dt>{{ item.status === 'SCHEDULED' ? 'Takes effect' : 'Scheduled for' }}</dt>
    <dd :data-testid="`${prefix}-effective`">{{ timeInZoneOf(item.effectiveAt, session.workingHours.zone) }}</dd>
  </div>
  <div v-if="item.vetoedAt !== null">
    <dt>Vetoed</dt>
    <dd :data-testid="`${prefix}-vetoed`">{{ whoOf(item.vetoedBy, item.vetoedByName) }}, {{ timeOf(item.vetoedAt) }}</dd>
  </div>
  <div v-if="item.vetoReason !== null"><dt>Why vetoed</dt><dd :data-testid="`${prefix}-veto-reason`">{{ item.vetoReason }}</dd></div>
  <div v-if="item.failure !== null"><dt>Why it failed</dt><dd :data-testid="`${prefix}-failure`">{{ item.failure }}</dd></div>
</template>
