<script setup lang="ts">
import type { OpsRequest } from '@idp/api-client'
import { Badge, Banner, Button, DataList, PageHeader, type DataColumn } from '@idp/ui'
import { computed, onMounted } from 'vue'
import { RouterLink } from 'vue-router'
import { useOps } from '../context'
import { pendingFirst, progressOf, requestKindOf, requestSubjectOf, statusVariant, timeOf, whoOf } from '../format'
import { usePaged } from '../paged'

const { ops, open } = useOps()

const { items, next, problem, loading, load, more } = usePaged<OpsRequest>(async (cursor) => {
  const page = await ops.client.listRequests(undefined, cursor)
  return { items: page.requests, next: page.next }
})
const requests = computed(() => items.value && pendingFirst(items.value))

const columns: DataColumn<OpsRequest>[] = [
  { key: 'status', label: 'Status' },
  { key: 'kind', label: 'Kind', value: (it) => requestKindOf(it.kind) },
  { key: 'subject', label: 'Tenant' },
  { key: 'author', label: 'Author', value: (it) => whoOf(it.author, it.authorName) },
  { key: 'approvals', label: 'Approvals', value: progressOf },
  { key: 'created', label: 'Submitted', value: (it) => timeOf(it.createdAt) },
]

onMounted(load)
</script>

<template>
  <PageHeader title="Tenant requests" description="Waiting ones first, then the newest. Nothing applies before the approvals.">
    <template #actions>
      <Button variant="primary" :disabled="!open" data-testid="new-tenant-request" @click="$router.push({ name: 'new-tenant' })">New tenant request</Button>
    </template>
  </PageHeader>
  <Banner v-if="problem" variant="danger" data-testid="requests-problem">{{ problem }}</Banner>
  <p v-if="requests === null && loading" class="muted">Loading…</p>
  <DataList
    v-if="requests !== null"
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
      <RouterLink :to="{ name: 'request', params: { id: row.id } }" data-testid="request-link">{{ requestSubjectOf(row) }}</RouterLink>
    </template>
  </DataList>
  <div v-if="next !== null" class="actions">
    <Button :loading="loading" data-testid="more-requests" @click="more">Show older requests</Button>
  </div>
</template>

<style scoped src="./page.css"></style>
