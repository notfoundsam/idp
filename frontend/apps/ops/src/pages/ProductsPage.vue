<script setup lang="ts">
import type { OpsCatalogChange, OpsProduct } from '@idp/api-client'
import { Badge, Banner, Button, DataList, PageHeader, Section, type DataColumn } from '@idp/ui'
import { onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { problemOf } from '../api'
import { useOps } from '../context'
import { catalogKindOf, catalogSubjectOf, pendingFirst, progressOf, statusVariant, timeOf, whoOf } from '../format'

const { ops, open } = useOps()

const products = ref<OpsProduct[] | null>(null)
const changes = ref<OpsCatalogChange[] | null>(null)
const problem = ref<string | null>(null)

const productColumns: DataColumn<OpsProduct>[] = [
  { key: 'name', label: 'Name' },
  { key: 'state', label: 'State' },
  { key: 'acs', label: 'ACS URL', value: (it) => it.settings.acsUrl },
  { key: 'keys', label: 'Keys', value: (it) => String(it.keys.length) },
  { key: 'created', label: 'Since', value: (it) => timeOf(it.createdAt) },
]

const changeColumns: DataColumn<OpsCatalogChange>[] = [
  { key: 'status', label: 'Status' },
  { key: 'kind', label: 'Kind', value: catalogKindOf },
  { key: 'subject', label: 'Product' },
  { key: 'author', label: 'Author', value: (it) => whoOf(it.author, it.authorName) },
  { key: 'approvals', label: 'Approvals', value: progressOf },
  { key: 'created', label: 'Submitted', value: (it) => timeOf(it.createdAt) },
]

onMounted(async () => {
  try {
    const [listed, submitted] = await Promise.all([ops.client.listProducts(), ops.client.listCatalogChanges()])
    products.value = listed.products
    changes.value = pendingFirst(submitted.changes)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
})
</script>

<template>
  <PageHeader title="Products" description="Each is registered once for every tenant. A change of one waits for approvals and a delay.">
    <template #actions>
      <Button variant="primary" :disabled="!open" data-testid="register-product" @click="$router.push({ name: 'new-product' })">Register a product</Button>
    </template>
  </PageHeader>
  <Banner v-if="problem" variant="danger" data-testid="products-problem">{{ problem }}</Banner>
  <p v-else-if="products === null || changes === null" class="muted">Loading…</p>
  <template v-else>
    <Section title="Products">
      <DataList label="Products" :columns="productColumns" :rows="products" :row-key="(it) => it.id" row-test-id="product-row" empty-title="No products yet" empty-test-id="no-products">
        <template #cell-name="{ row }">
          <RouterLink :to="{ name: 'product', params: { id: row.id } }" data-testid="product-link">{{ row.settings.name }}</RouterLink>
        </template>
        <template #cell-state="{ row }">
          <Badge :variant="row.suspendedAt === null ? 'success' : 'danger'">{{ row.suspendedAt === null ? 'RUNNING' : 'SUSPENDED' }}</Badge>
        </template>
      </DataList>
    </Section>
    <Section title="Changes" description="Every waiting change first, then the newest decided ones.">
      <DataList
        label="Changes of products"
        :columns="changeColumns"
        :rows="changes"
        :row-key="(it) => it.id"
        :row-status="(it) => it.status"
        row-test-id="catalog-change-row"
        empty-title="No changes yet"
      >
        <template #cell-status="{ row }">
          <Badge :variant="statusVariant(row.status)">{{ row.status }}</Badge>
        </template>
        <template #cell-subject="{ row }">
          <RouterLink :to="{ name: 'catalog-change', params: { id: row.id } }" data-testid="catalog-change-link">{{ catalogSubjectOf(row) }}</RouterLink>
        </template>
      </DataList>
    </Section>
  </template>
</template>

<style scoped src="./page.css"></style>
