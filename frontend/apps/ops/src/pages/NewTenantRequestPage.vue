<script setup lang="ts">
import type { OpsFeature, OpsOverrides, OpsPlan, OpsProduct, OpsTenant } from '@idp/api-client'
import { Banner, Button, Field, PageHeader } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { problemOf } from '../api'
import { useOps } from '../context'
import { FEATURES, planHas, PLANS } from '../format'

/**
 * One form for the three tenant requests: a new tenant, other entitlements of a tenant, and a new admin invitation. An entitlement
 * request is the whole target, so the form starts from what the tenant holds now.
 */
const props = defineProps<{ kind: 'CREATE' | 'ENTITLEMENTS' | 'REINVITE'; tenantId?: string }>()
const { ops, open } = useOps()
const router = useRouter()

const TITLES = new Map([
  ['CREATE', 'New tenant request'],
  ['ENTITLEMENTS', 'Request other entitlements'],
  ['REINVITE', 'Request a new admin invitation'],
])

const companyName = ref('')
const customerRef = ref('')
const subdomain = ref('')
const contact = ref('')
const plan = ref<OpsPlan>('FREE')
const grants = ref<OpsFeature[]>([])
const maxUsers = ref('')
/** Those to choose from. Null when they could not be read: the request then names none, and a tenant keeps those it holds. */
const offered = ref<OpsProduct[] | null>(null)
const products = ref<string[]>([])

const tenant = ref<OpsTenant | null>(null)
const withoutProducts = computed(
  () => (offered.value ?? []).length > 0 && products.value.length === 0 && (props.kind === 'CREATE' || tenant.value !== null),
)
const busy = ref(false)
const problem = ref<string | null>(null)

const entitlements = computed(() => props.kind !== 'REINVITE')

/** The plan brings the feature, or the operator grants it. Grants the plan brings stay as they were, for whoever goes back to FREE. */
const has = (feature: OpsFeature) => planHas(plan.value, feature) || grants.value.includes(feature)
const extraGrants = computed(() => grants.value.filter((it) => !planHas(plan.value, it)))
const choosesSubdomain = computed(() => props.kind === 'CREATE' && has('CUSTOM_SUBDOMAIN'))

function toggle(feature: OpsFeature) {
  grants.value = grants.value.includes(feature) ? grants.value.filter((it) => it !== feature) : [...grants.value, feature]
}

/** The rule of `Subdomain` of the backend, but for the names it reserves. */
const SUBDOMAIN = /^(?!t-)(?!.*--)[a-z][a-z0-9-]{1,28}[a-z0-9]$/
const subdomainInvalid = computed(() => choosesSubdomain.value && subdomain.value.trim() !== '' && !SUBDOMAIN.test(subdomain.value.trim()))
const maxUsersInvalid = computed(() => maxUsers.value.trim() !== '' && !/^\d{1,15}$/.test(maxUsers.value.trim()))

const blankToNull = (value: string) => (value.trim() === '' ? null : value.trim())

function overrides(): OpsOverrides {
  const value = maxUsers.value.trim()
  return value === '' ? {} : { MAX_USERS: Number(value) }
}

async function submit() {
  if (maxUsersInvalid.value || subdomainInvalid.value) return
  busy.value = true
  problem.value = null
  try {
    const target = { plan: plan.value, grants: extraGrants.value, overrides: overrides(), ...(offered.value === null ? {} : { products: [...products.value] }) }
    const created =
      props.kind === 'CREATE'
        ? await ops.client.requestTenant({
            companyName: companyName.value.trim(),
            customerRef: blankToNull(customerRef.value),
            subdomain: choosesSubdomain.value ? blankToNull(subdomain.value) : null,
            contact: contact.value.trim(),
            ...target,
          })
        : props.kind === 'ENTITLEMENTS'
          ? await ops.client.requestTenantEntitlements(props.tenantId ?? '', target)
          : await ops.client.requestAdminReinvite(props.tenantId ?? '', contact.value.trim())
    await router.push({ name: 'request', params: { id: created.id } })
  } catch (error) {
    problem.value = problemOf(error, choosesSubdomain.value ? 'create' : 'submit')
  } finally {
    busy.value = false
  }
}

/** A stopped product is offered only to a tenant that holds it, so that it can stay or go. */
const held = computed(() => new Set(tenant.value?.products.map((it) => it.id)))

onMounted(async () => {
  if (entitlements.value) {
    offered.value = await ops.client
      .listProducts()
      .then((it) => it.products)
      .catch(() => null)
  }
  if (props.tenantId === undefined) return
  try {
    tenant.value = await ops.client.getTenant(props.tenantId)
    plan.value = tenant.value.plan
    grants.value = [...tenant.value.grants]
    products.value = tenant.value.products.map((it) => it.id)
    const limit = new Map(Object.entries(tenant.value.overrides)).get('MAX_USERS')
    maxUsers.value = limit === undefined ? '' : String(limit)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
})
</script>

<template>
  <p v-if="tenantId">
    <RouterLink :to="{ name: 'tenant', params: { id: tenantId } }">← {{ tenant?.name ?? 'Tenant' }}</RouterLink>
  </p>
  <p v-else><RouterLink :to="{ name: 'requests' }">← Tenant requests</RouterLink></p>
  <PageHeader :title="TITLES.get(kind) ?? ''" description="It waits for the approvals of other operators. Nothing changes before." />
  <form class="form" data-testid="tenant-request-form" @submit.prevent="submit">
    <Banner v-if="problem" variant="danger" data-testid="submit-problem">{{ problem }}</Banner>
    <Banner v-if="kind === 'REINVITE'" variant="warning">
      Only for an address the customer proved outside the system: see the runbook first. A holder of the address starts over as an
      invited admin.
    </Banner>
    <template v-if="kind === 'CREATE'">
      <Field id="company" v-model="companyName" label="Company" maxlength="200" required autocomplete="off" />
      <Field id="customer-ref" v-model="customerRef" label="Customer reference" hint="CRM id or contract number, optional" maxlength="100" autocomplete="off" />
    </template>
    <Field
      v-if="kind !== 'ENTITLEMENTS'"
      id="contact"
      v-model="contact"
      :label="kind === 'CREATE' ? 'First admin' : 'Address of the new admin'"
      type="email"
      maxlength="254"
      required
      autocomplete="off"
    />
    <template v-if="entitlements">
      <Field id="plan" label="Plan">
        <template #default="{ control }">
          <select v-bind="control" v-model="plan" name="plan" data-testid="plan">
            <option v-for="option in PLANS" :key="option" :value="option">{{ option }}</option>
          </select>
        </template>
      </Field>
      <fieldset class="choices">
        <legend>Features, those of the plan and grants on top of it</legend>
        <label v-for="feature in FEATURES" :key="feature" class="choice">
          <input
            type="checkbox"
            :checked="has(feature)"
            :disabled="planHas(plan, feature)"
            :data-testid="`grant-${feature}`"
            @change="toggle(feature)"
          />
          <span class="mono">{{ feature }}</span>
        </label>
      </fieldset>
      <Field
        v-if="choosesSubdomain"
        id="subdomain"
        v-model="subdomain"
        label="Subdomain"
        hint="The address of the tenant. 3 to 30 of a-z, 0-9 and hyphens, a letter first"
        maxlength="30"
        required
        autocomplete="off"
        autocapitalize="none"
        spellcheck="false"
        :error="subdomainInvalid ? '3 to 30 of a-z, 0-9 and single hyphens, a letter first, no hyphen last, and no t- at the start' : null"
      />
      <p v-else-if="kind === 'CREATE'" class="muted" data-testid="subdomain-generated">
        The tenant gets a generated subdomain. Choosing one takes the plan HUB or the grant CUSTOM_SUBDOMAIN.
      </p>
      <p v-if="offered === null" class="muted" data-testid="products-unknown">
        The products could not be read. {{ kind === 'CREATE' ? 'The tenant starts without any.' : 'The tenant keeps those it holds.' }}
      </p>
      <fieldset v-else-if="offered.length > 0" class="choices">
        <legend>Products</legend>
        <label v-for="product in offered" :key="product.id" class="choice">
          <input
            v-model="products"
            type="checkbox"
            :value="product.id"
            :disabled="product.suspendedAt !== null && !held.has(product.id)"
            :data-testid="`product-${product.settings.name}`"
          />
          {{ product.settings.name }}<template v-if="product.suspendedAt !== null"> (suspended)</template>
        </label>
      </fieldset>
      <Banner v-if="withoutProducts" variant="warning" data-testid="no-product-chosen">
        No product is chosen. Until a later request adds one, no product can bring its users to this tenant or let them in.
      </Banner>
      <Field
        id="max-users"
        v-model="maxUsers"
        label="MAX_USERS override"
        hint="Empty keeps the limit of the plan"
        inputmode="numeric"
        autocomplete="off"
        :error="maxUsersInvalid ? 'A whole number, 0 or more' : null"
      />
    </template>
    <div class="actions">
      <Button type="submit" variant="primary" :loading="busy" :disabled="!open" data-testid="submit-request">Submit for approval</Button>
    </div>
  </form>
</template>

<style scoped src="./page.css"></style>
