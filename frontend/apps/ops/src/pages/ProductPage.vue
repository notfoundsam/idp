<script setup lang="ts">
import type { OpsProduct } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DescriptionList, Dialog, Field, PageHeader, Section } from '@idp/ui'
import { onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { problemOf } from '../api'
import ProductSettingsTable from '../components/ProductSettingsTable.vue'
import { useOps } from '../context'
import { timeOf } from '../format'

const props = defineProps<{ id: string }>()
const { ops, open } = useOps()
const router = useRouter()

const product = ref<OpsProduct | null>(null)
const problem = ref<string | null>(null)

async function load() {
  try {
    product.value = await ops.client.getProduct(props.id)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
}

/** Suspending and revoking a key apply at once, without approvals and at any hour, and the page reads the product anew. */
async function act(action: () => Promise<unknown>) {
  await action()
  await load()
}

const adding = ref(false)
const publicKey = ref('')
const busy = ref(false)
const keyProblem = ref<string | null>(null)

async function addKey() {
  busy.value = true
  keyProblem.value = null
  try {
    const created = await ops.client.submitCatalogChange({ kind: 'ADD_KEY', productId: props.id, publicKey: publicKey.value.trim() })
    adding.value = false
    await router.push({ name: 'catalog-change', params: { id: created.id } })
  } catch (error) {
    keyProblem.value = problemOf(error, 'submit')
  } finally {
    busy.value = false
  }
}

onMounted(load)
</script>

<template>
  <p><RouterLink :to="{ name: 'products' }">← Products</RouterLink></p>
  <Banner v-if="problem" variant="danger" data-testid="product-problem">{{ problem }}</Banner>
  <p v-else-if="product === null" class="muted">Loading…</p>
  <template v-else>
    <PageHeader :title="product.settings.name">
      <template #meta>
        <Badge :variant="product.suspendedAt === null ? 'success' : 'danger'" data-testid="product-state">{{ product.suspendedAt === null ? 'RUNNING' : 'SUSPENDED' }}</Badge>
      </template>
    </PageHeader>
    <Banner v-if="product.suspendedAt !== null" variant="warning" data-testid="suspended-note">
      Nobody signs in to it and it calls no API since {{ timeOf(product.suspendedAt) }}. A change of its settings may let it run again.
    </Banner>
    <Section title="Settings">
      <DescriptionList>
        <div><dt>Id</dt><dd class="mono" data-testid="product-id">{{ product.id }}</dd></div>
        <div><dt>Entity ID</dt><dd class="mono">{{ product.entityId }}</dd></div>
      </DescriptionList>
      <ProductSettingsTable :columns="[{ label: 'Now', settings: product.settings }]" />
      <template #actions>
        <Button :disabled="!open" data-testid="change-product" @click="$router.push({ name: 'change-product', params: { productId: product.id } })">
          Request other settings
        </Button>
      </template>
    </Section>
    <Section title="Keys" description="The backend of the product signs its calls with the private half. Two at most, so a new one joins before the old one goes.">
      <p v-if="product.keys.length === 0" class="muted" data-testid="no-keys">None: the product calls no API.</p>
      <ul v-else class="keys">
        <li v-for="key in product.keys" :key="key.kid" class="keys__key" data-testid="product-key">
          <span class="mono">{{ key.kid }}</span>
          <span class="muted">since {{ timeOf(key.addedAt) }}</span>
          <ConfirmDialog title="Revoke this key?" confirm-label="Revoke" :action="() => act(() => ops.client.revokeProductKey(id, key.kid))" danger>
            <template #trigger><Button variant="danger" data-testid="revoke-key">Revoke</Button></template>
            {{ product.settings.name }} can no longer call the API with it, for any tenant. It takes effect at once, and every operator
            gets a mail. A new key waits for approvals.
            <template #error="{ error }"><Banner variant="danger">{{ problemOf(error, 'product') }}</Banner></template>
          </ConfirmDialog>
        </li>
      </ul>
      <template v-if="product.keys.length < 2" #actions>
        <Dialog v-model:open="adding" title="Add a key" description="It works after the approvals and the delay.">
          <template #trigger><Button :disabled="!open" data-testid="add-key">Add a key</Button></template>
          <form id="key-form" class="form" @submit.prevent="addKey">
            <Banner v-if="keyProblem" variant="danger" data-testid="key-problem">{{ keyProblem }}</Banner>
            <Field id="public-key" label="Public key" hint="ECDSA P-256 as PEM">
              <template #default="{ control }"><textarea v-bind="control" v-model="publicKey" class="mono" rows="5" required /></template>
            </Field>
          </form>
          <template #actions>
            <Button type="submit" form="key-form" variant="primary" :loading="busy" data-testid="submit-key">Submit for approval</Button>
          </template>
        </Dialog>
      </template>
    </Section>
    <Section v-if="product.suspendedAt === null" title="Stop it" danger>
      <ConfirmDialog title="Suspend this product?" confirm-label="Suspend" :action="() => act(() => ops.client.suspendProduct(id))" danger>
        <template #trigger><Button variant="danger" data-testid="suspend-product">Suspend</Button></template>
        Nobody of any tenant signs in to {{ product.settings.name }} any more, and it calls no API. It takes effect at once, and every
        operator gets a mail. Only a change that other operators approve lets it run again, after the delay.
        <template #error="{ error }"><Banner variant="danger">{{ problemOf(error, 'product') }}</Banner></template>
      </ConfirmDialog>
    </Section>
  </template>
</template>

<style scoped src="./page.css"></style>

<style scoped>
.keys {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  margin: 0;
  padding: 0;
  list-style: none;
}

.keys__key {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
}
</style>
