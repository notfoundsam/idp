<script setup lang="ts">
import type { OpsListedTenant, OpsTenantFilter, OpsTenantStatus } from '@idp/api-client'
import { Badge, Banner, Button, DataList, Field, PageHeader, type DataColumn } from '@idp/ui'
import { computed, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { useOps } from '../context'
import { PLANS, statusVariant, timeOf } from '../format'
import { usePaged } from '../paged'

const { ops, open } = useOps()
const route = useRoute()
const router = useRouter()

const EVERY = 'ALL'
const IN_USE: readonly OpsTenantStatus[] = ['REQUESTED', 'APPROVED', 'PROVISIONING', 'ACTIVE', 'SUSPENDED']
const STATUSES: readonly OpsTenantStatus[] = [...IN_USE, 'OFFBOARDING', 'DELETED']

/** What narrows the list is in the address of the page, so going back from a tenant keeps it. */
const text = (name: string) => {
  const value = route.query[name]
  return typeof value === 'string' ? value : ''
}
const narrow = (name: string, value: string) => void router.replace({ query: { ...route.query, [name]: value === '' ? undefined : value } })

const filter = computed<OpsTenantFilter>(() => {
  const status = STATUSES.find((it) => it === text('status'))
  return {
    search: text('search') || undefined,
    statuses: text('status') === EVERY ? [] : status === undefined ? IN_USE : [status],
    plan: PLANS.find((it) => it === text('plan')),
  }
})
const status = computed({ get: () => text('status'), set: (value) => narrow('status', value) })
const plan = computed({ get: () => text('plan'), set: (value) => narrow('plan', value) })
const search = ref(text('search'))
watch(
  () => text('search'),
  (value) => (search.value = value),
)

const { items: tenants, next, problem, loading, load, more } = usePaged<OpsListedTenant>(async (cursor) => {
  const page = await ops.client.listTenants(filter.value, cursor)
  return { items: page.tenants, next: page.next }
})
watch(() => JSON.stringify(filter.value), load, { immediate: true })

const columns: DataColumn<OpsListedTenant>[] = [
  { key: 'name', label: 'Name' },
  { key: 'address', label: 'Address', value: (it) => it.address ?? '—' },
  { key: 'status', label: 'Status' },
  { key: 'plan', label: 'Plan', value: (it) => it.plan },
  { key: 'products', label: 'Products', value: (it) => it.products.join(', ') || 'None' },
  { key: 'created', label: 'Since', value: (it) => timeOf(it.createdAt) },
]
</script>

<template>
  <PageHeader title="Tenants" description="The newest first. Open one to change its plan or products, or to suspend or offboard it.">
    <template #actions>
      <Button variant="primary" :disabled="!open" data-testid="new-tenant-request" @click="$router.push({ name: 'new-tenant' })">New tenant request</Button>
    </template>
  </PageHeader>
  <form class="filter" role="search" aria-label="Find tenants" data-testid="tenant-filter" @submit.prevent="narrow('search', search.trim())">
    <Field id="tenant-search" v-model="search" label="Name or address" type="search" maxlength="200" autocomplete="off" />
    <Field id="tenant-status-filter" label="Status">
      <template #default="{ control }">
        <select v-bind="control" v-model="status">
          <option value="">In use</option>
          <option v-for="it in STATUSES" :key="it" :value="it">{{ it }}</option>
          <option :value="EVERY">All, deleted ones too</option>
        </select>
      </template>
    </Field>
    <Field id="tenant-plan-filter" label="Plan">
      <template #default="{ control }">
        <select v-bind="control" v-model="plan">
          <option value="">Any</option>
          <option v-for="it in PLANS" :key="it" :value="it">{{ it }}</option>
        </select>
      </template>
    </Field>
    <Button type="submit">Find</Button>
  </form>
  <Banner v-if="problem" variant="danger" data-testid="tenants-problem">{{ problem }}</Banner>
  <p v-if="tenants === null && loading" class="muted" role="status">Loading…</p>
  <DataList
    v-if="tenants !== null"
    label="Tenants"
    :columns="columns"
    :rows="tenants"
    :row-key="(it) => it.id"
    :row-status="(it) => it.status"
    row-test-id="tenant-row"
    empty-title="No tenant matches"
    empty-test-id="no-tenants"
  >
    <template #cell-name="{ row }">
      <RouterLink :to="{ name: 'tenant', params: { id: row.id } }" data-testid="tenant-link">{{ row.name }}</RouterLink>
    </template>
    <template #cell-status="{ row }">
      <Badge :variant="statusVariant(row.status)">{{ row.status }}</Badge>
    </template>
  </DataList>
  <div v-if="next !== null" class="actions">
    <Button :loading="loading" data-testid="more-tenants" @click="more">Show more tenants</Button>
  </div>
</template>

<style scoped src="./page.css"></style>
<style scoped>
.filter {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 11rem), 1fr));
  align-items: end;
  gap: var(--space-3) var(--space-4);
}
</style>
