<script setup lang="ts">
import type { OpsCatalogChange } from '@idp/api-client'
import { Badge, Banner, DescriptionList, PageHeader, Section } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { problemOf } from '../api'
import DecisionPanel from '../components/DecisionPanel.vue'
import ProductSettingsTable from '../components/ProductSettingsTable.vue'
import ScheduleDetails from '../components/ScheduleDetails.vue'
import { useOps } from '../context'
import { approvalsOf, catalogKindOf, catalogSubjectOf, statusVariant, timeOf, whoOf } from '../format'

const props = defineProps<{ id: string }>()
const { ops } = useOps()

const change = ref<OpsCatalogChange | null>(null)
const problem = ref<string | null>(null)

const compared = computed(() => {
  const shown = change.value
  if (shown === null || shown.to === null) return []
  return [...(shown.from === null ? [] : [{ label: 'When submitted', settings: shown.from }]), { label: 'Requested', settings: shown.to }]
})

async function load() {
  try {
    change.value = await ops.client.getCatalogChange(props.id)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
}

onMounted(load)
</script>

<template>
  <p><RouterLink :to="{ name: 'products' }">← Products</RouterLink></p>
  <Banner v-if="problem" variant="danger" data-testid="change-problem">{{ problem }}</Banner>
  <p v-else-if="change === null" class="muted">Loading…</p>
  <template v-else>
    <PageHeader :title="`${catalogKindOf(change)}: ${catalogSubjectOf(change)}`">
      <template #meta>
        <Badge :variant="statusVariant(change.status)" data-testid="change-status">{{ change.status }}</Badge>
      </template>
    </PageHeader>
    <DecisionPanel
      noun="change"
      :item="change"
      delayed
      :approve="() => ops.client.approveCatalogChange(id)"
      :reject="(reason) => ops.client.rejectCatalogChange(id, reason)"
      :cancel="() => ops.client.cancelCatalogChange(id)"
      :veto="(reason) => ops.client.vetoCatalogChange(id, reason)"
      @decided="load"
    />
    <Section title="Change">
      <DescriptionList>
        <div v-if="change.productId !== null">
          <dt>Product</dt>
          <dd><RouterLink :to="{ name: 'product', params: { id: change.productId } }" data-testid="change-product-link">{{ catalogSubjectOf(change) }}</RouterLink></dd>
        </div>
        <div v-if="change.entityId !== null"><dt>Entity ID</dt><dd class="mono" data-testid="change-entity-id">{{ change.entityId }}</dd></div>
        <div v-if="change.kid !== null"><dt>New key</dt><dd class="mono" data-testid="change-kid">{{ change.kid }}</dd></div>
        <div v-if="change.resume"><dt>Suspension</dt><dd data-testid="change-resume">Ends once the change takes effect</dd></div>
        <div><dt>Author</dt><dd data-testid="change-author">{{ whoOf(change.author, change.authorName) }}</dd></div>
        <div><dt>Submitted</dt><dd>{{ timeOf(change.createdAt) }}</dd></div>
        <div>
          <dt>Approvals</dt>
          <dd data-testid="change-approvals">
            {{ approvalsOf(change) }}<template v-if="change.approvals.length > 0">:
              {{ change.approvals.map((it) => whoOf(it.operator, it.operatorName)).join(', ') }}</template>
          </dd>
        </div>
        <div v-if="change.decidedAt !== null"><dt>Decided</dt><dd>{{ whoOf(change.decidedBy, change.decidedByName) }}, {{ timeOf(change.decidedAt) }}</dd></div>
        <div v-if="change.reason !== null"><dt>Reason</dt><dd data-testid="change-reason">{{ change.reason }}</dd></div>
        <ScheduleDetails :item="change" prefix="change" />
      </DescriptionList>
    </Section>
    <Section v-if="compared.length > 0" title="Settings" description="Rows that differ are marked. Check the ACS URL with the team of the product: the logins of every tenant go there.">
      <ProductSettingsTable :columns="compared" />
    </Section>
  </template>
</template>

<style scoped src="./page.css"></style>
