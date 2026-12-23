<script setup lang="ts">
import type { OpsOperatorChange } from '@idp/api-client'
import { Badge, Banner, DescriptionList, PageHeader, Section } from '@idp/ui'
import { onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { problemOf } from '../api'
import DecisionPanel from '../components/DecisionPanel.vue'
import { useOps } from '../context'
import { approvalsOf, changeKindOf, changeSubjectOf, statusVariant, timeInZoneOf, timeOf, whoOf } from '../format'

const props = defineProps<{ id: string }>()
const { ops, session } = useOps()

const change = ref<OpsOperatorChange | null>(null)
const problem = ref<string | null>(null)

async function load() {
  try {
    change.value = await ops.client.getOperatorChange(props.id)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
}

onMounted(load)
</script>

<template>
  <p><RouterLink :to="{ name: 'operators' }">← Operators</RouterLink></p>
  <Banner v-if="problem" variant="danger" data-testid="change-problem">{{ problem }}</Banner>
  <p v-else-if="change === null" class="muted">Loading…</p>
  <template v-else>
    <PageHeader :title="`${changeKindOf(change.kind)}: ${changeSubjectOf(change)}`">
      <template #meta>
        <Badge :variant="statusVariant(change.status)" data-testid="change-status">{{ change.status }}</Badge>
      </template>
    </PageHeader>
    <DecisionPanel
      noun="change"
      :item="change"
      :target="change.operatorId"
      delayed
      :approve="() => ops.client.approveOperatorChange(id)"
      :reject="(reason) => ops.client.rejectOperatorChange(id, reason)"
      :cancel="() => ops.client.cancelOperatorChange(id)"
      :veto="(reason) => ops.client.vetoOperatorChange(id, reason)"
      @decided="load"
    />
    <Section title="Change">
      <DescriptionList>
        <div v-if="change.operatorId !== null">
          <dt>Operator</dt>
          <dd data-testid="change-operator">{{ whoOf(change.operatorId, change.operatorName) }}</dd>
        </div>
        <div v-if="change.displayName !== null"><dt>Display name</dt><dd data-testid="change-display-name">{{ change.displayName }}</dd></div>
        <div v-if="change.email !== null">
          <dt>Email</dt>
          <dd class="mono" data-testid="change-email">{{ change.email }}</dd>
        </div>
        <div><dt>Author</dt><dd data-testid="change-author">{{ whoOf(change.author, change.authorName) }}</dd></div>
        <div><dt>Submitted</dt><dd>{{ timeOf(change.createdAt) }}</dd></div>
        <div>
          <dt>Approvals</dt>
          <dd data-testid="change-approvals">
            {{ approvalsOf(change) }}<template v-if="change.approvals.length > 0">:
              {{ change.approvals.map((it) => whoOf(it.operator, it.operatorName)).join(', ') }}</template>
          </dd>
        </div>
        <div v-if="change.decidedAt !== null">
          <dt>Decided</dt>
          <dd data-testid="change-decided">{{ whoOf(change.decidedBy, change.decidedByName) }}, {{ timeOf(change.decidedAt) }}</dd>
        </div>
        <div v-if="change.reason !== null"><dt>Reason</dt><dd data-testid="change-reason">{{ change.reason }}</dd></div>
        <div v-if="change.effectiveAt !== null">
          <dt>{{ change.status === 'SCHEDULED' ? 'Takes effect' : 'Scheduled for' }}</dt>
          <dd data-testid="change-effective">{{ timeInZoneOf(change.effectiveAt, session.workingHours.zone) }}</dd>
        </div>
        <div v-if="change.vetoedAt !== null">
          <dt>Vetoed</dt>
          <dd data-testid="change-vetoed">{{ whoOf(change.vetoedBy, change.vetoedByName) }}, {{ timeOf(change.vetoedAt) }}</dd>
        </div>
        <div v-if="change.vetoReason !== null"><dt>Why vetoed</dt><dd data-testid="change-veto-reason">{{ change.vetoReason }}</dd></div>
        <div v-if="change.failure !== null"><dt>Why it failed</dt><dd data-testid="change-failure">{{ change.failure }}</dd></div>
      </DescriptionList>
      <p v-if="change.kind === 'ADD' && change.status === 'PENDING'" class="muted">
        Check the address: the enrolment link goes there after the last approval.
      </p>
    </Section>
  </template>
</template>

<style scoped src="./page.css"></style>
