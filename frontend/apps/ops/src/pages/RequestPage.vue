<script setup lang="ts">
import type { OpsRequest, OpsRequestedEntitlements, OpsTenant } from '@idp/api-client'
import { Badge, Banner, DescriptionList, PageHeader, Section } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { problemOf } from '../api'
import DecisionPanel from '../components/DecisionPanel.vue'
import EntitlementsTable from '../components/EntitlementsTable.vue'
import { useOps } from '../context'
import { approvalsOf, requestKindOf, requestSubjectOf, statusVariant, timeInZoneOf, timeOf, whoOf } from '../format'

const props = defineProps<{ id: string }>()
const { ops, session } = useOps()

const request = ref<OpsRequest | null>(null)
const tenant = ref<OpsTenant | null>(null)
const problem = ref<string | null>(null)

const now = computed<OpsRequestedEntitlements | null>(() =>
  tenant.value === null ? null : { plan: tenant.value.plan, grants: tenant.value.grants, overrides: tenant.value.overrides },
)

/** What a tenant or entitlement request asks for against the tenant now, and against the tenant when the request was submitted. */
const compared = computed(() => {
  const shown = request.value
  if (shown === null || shown.to === null) return []
  return [
    ...(shown.from === null ? [] : [{ label: 'When submitted', entitlements: shown.from }]),
    { label: shown.tenantId === null ? 'Now (no tenant yet)' : 'Now', entitlements: now.value },
    { label: 'Requested', entitlements: shown.to },
  ]
})

/** A tenant that cannot be read, such as one deleted since, leaves the request readable with its state now unknown. */
async function load() {
  try {
    request.value = await ops.client.getRequest(props.id)
  } catch (error) {
    problem.value = problemOf(error, 'load')
    return
  }
  const tenantId = request.value.tenantId
  tenant.value = tenantId === null ? null : await ops.client.getTenant(tenantId).catch(() => null)
}

onMounted(load)
</script>

<template>
  <p><RouterLink :to="{ name: 'requests' }">← Tenant requests</RouterLink></p>
  <Banner v-if="problem" variant="danger" data-testid="request-problem">{{ problem }}</Banner>
  <p v-else-if="request === null" class="muted">Loading…</p>
  <template v-else>
    <PageHeader :title="`${requestKindOf(request.kind)}: ${requestSubjectOf(request)}`">
      <template #meta>
        <Badge :variant="statusVariant(request.status)" data-testid="request-status">{{ request.status }}</Badge>
      </template>
    </PageHeader>
    <DecisionPanel
      noun="request"
      :item="request"
      :delayed="request.kind === 'REINVITE'"
      :approve="() => ops.client.approveRequest(id)"
      :reject="(reason) => ops.client.rejectRequest(id, reason)"
      :cancel="() => ops.client.cancelRequest(id)"
      :veto="(reason) => ops.client.vetoRequest(id, reason)"
      @decided="load"
    />
    <Section title="Request">
      <DescriptionList>
        <div><dt>Author</dt><dd data-testid="request-author">{{ whoOf(request.author, request.authorName) }}</dd></div>
        <div><dt>Submitted</dt><dd>{{ timeOf(request.createdAt) }}</dd></div>
        <div>
          <dt>Approvals</dt>
          <dd data-testid="request-approvals">
            {{ approvalsOf(request) }}<template v-if="request.approvals.length > 0">:
              {{ request.approvals.map((it) => whoOf(it.operator, it.operatorName)).join(', ') }}</template>
          </dd>
        </div>
        <div v-if="request.decidedAt !== null">
          <dt>Decided</dt>
          <dd data-testid="request-decided">{{ whoOf(request.decidedBy, request.decidedByName) }}, {{ timeOf(request.decidedAt) }}</dd>
        </div>
        <div v-if="request.reason !== null"><dt>Reason</dt><dd data-testid="request-reason">{{ request.reason }}</dd></div>
        <div v-if="request.effectiveAt !== null">
          <dt>{{ request.status === 'SCHEDULED' ? 'Takes effect' : 'Scheduled for' }}</dt>
          <dd data-testid="request-effective">{{ timeInZoneOf(request.effectiveAt, session.workingHours.zone) }}</dd>
        </div>
        <div v-if="request.vetoedAt !== null">
          <dt>Vetoed</dt>
          <dd data-testid="request-vetoed">{{ whoOf(request.vetoedBy, request.vetoedByName) }}, {{ timeOf(request.vetoedAt) }}</dd>
        </div>
        <div v-if="request.vetoReason !== null"><dt>Why vetoed</dt><dd data-testid="request-veto-reason">{{ request.vetoReason }}</dd></div>
        <div v-if="request.failure !== null"><dt>Why it failed</dt><dd data-testid="request-failure">{{ request.failure }}</dd></div>
        <div v-if="request.companyName !== null"><dt>Company</dt><dd>{{ request.companyName }}</dd></div>
        <div v-if="request.customerRef !== null"><dt>Customer reference</dt><dd>{{ request.customerRef }}</dd></div>
        <div>
          <dt>Subdomain</dt>
          <dd class="mono" data-testid="request-subdomain">{{ request.subdomain ?? 'generated at the last approval' }}</dd>
        </div>
        <div v-if="request.contactMask !== null"><dt>Contact</dt><dd data-testid="request-contact">{{ request.contactMask }}</dd></div>
        <div v-if="request.tenantId !== null">
          <dt>Tenant</dt>
          <dd>
            <RouterLink :to="{ name: 'tenant', params: { id: request.tenantId } }" class="mono" data-testid="request-tenant">
              {{ tenant?.name ?? request.tenantId }}
            </RouterLink>
          </dd>
        </div>
      </DescriptionList>
    </Section>
    <Section v-if="compared.length > 0" title="Entitlements" description="Rows that differ are marked.">
      <EntitlementsTable :columns="compared" />
    </Section>
  </template>
</template>

<style scoped src="./page.css"></style>
