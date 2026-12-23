<script setup lang="ts">
import type { OpsRequest } from '@idp/api-client'
import { Badge, Banner, Button, DataList, PageHeader, type DataColumn } from '@idp/ui'
import { onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { problemOf } from '../api'
import { useOps } from '../context'
import { approvalsOf, pendingFirst, requestKindOf, statusVariant, timeOf, whoOf } from '../format'

const { ops } = useOps()

const requests = ref<OpsRequest[] | null>(null)
const problem = ref<string | null>(null)

const subjectOf = (request: OpsRequest) => request.companyName ?? request.subdomain ?? request.tenantId ?? '—'

const columns: DataColumn<OpsRequest>[] = [
  { key: 'status', label: 'Status' },
  { key: 'kind', label: 'Kind', value: (it) => requestKindOf(it.kind) },
  { key: 'subject', label: 'Tenant' },
  { key: 'author', label: 'Author', value: (it) => whoOf(it.author, it.authorName) },
  { key: 'approvals', label: 'Approvals', value: approvalsOf },
  { key: 'created', label: 'Submitted', value: (it) => timeOf(it.createdAt) },
]

onMounted(async () => {
  try {
    requests.value = pendingFirst((await ops.client.listRequests()).requests)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
})
</script>

<template>
  <PageHeader title="Tenant requests" description="The newest 100, waiting ones first. Nothing applies before the approvals.">
    <template #actions>
      <Button variant="primary" data-testid="new-tenant-request" @click="$router.push({ name: 'new-tenant' })">New tenant request</Button>
    </template>
  </PageHeader>
  <Banner v-if="problem" variant="danger" data-testid="requests-problem">{{ problem }}</Banner>
  <p v-else-if="requests === null" class="muted">Loading…</p>
  <DataList
    v-else
    label="Tenant requests"
    :columns="columns"
    :rows="requests"
    :row-key="(it) => it.id"
    :row-status="(it) => it.status"
    row-test-id="request-row"
    empty-title="No requests yet"
    empty-test-id="no-requests"
  >
    <template #cell-status="{ row }">
      <Badge :variant="statusVariant(row.status)">{{ row.status }}</Badge>
    </template>
    <template #cell-subject="{ row }">
      <RouterLink :to="{ name: 'request', params: { id: row.id } }" data-testid="request-link">{{ subjectOf(row) }}</RouterLink>
    </template>
  </DataList>
</template>

<style scoped src="./page.css"></style>
