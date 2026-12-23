<script setup lang="ts">
import type { OpsFeature, OpsOverrides, OpsPlan, OpsTenant } from '@idp/api-client'
import { Banner, Button, Field, PageHeader } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { problemOf } from '../api'
import { useOps } from '../context'
import { FEATURES, PLANS } from '../format'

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

const tenant = ref<OpsTenant | null>(null)
const busy = ref(false)
const problem = ref<string | null>(null)

const entitlements = computed(() => props.kind !== 'REINVITE')
const maxUsersInvalid = computed(() => maxUsers.value.trim() !== '' && !/^\d{1,15}$/.test(maxUsers.value.trim()))

const blankToNull = (value: string) => (value.trim() === '' ? null : value.trim())

function overrides(): OpsOverrides {
  const value = maxUsers.value.trim()
  return value === '' ? {} : { MAX_USERS: Number(value) }
}

async function submit() {
  if (maxUsersInvalid.value) return
  busy.value = true
  problem.value = null
  try {
    const target = { plan: plan.value, grants: [...grants.value], overrides: overrides() }
    const created =
      props.kind === 'CREATE'
        ? await ops.client.requestTenant({
            companyName: companyName.value.trim(),
            customerRef: blankToNull(customerRef.value),
            subdomain: blankToNull(subdomain.value),
            contact: contact.value.trim(),
            ...target,
          })
        : props.kind === 'ENTITLEMENTS'
          ? await ops.client.requestTenantEntitlements(props.tenantId ?? '', target)
          : await ops.client.requestAdminReinvite(props.tenantId ?? '', contact.value.trim())
    await router.push({ name: 'request', params: { id: created.id } })
  } catch (error) {
    problem.value = problemOf(error, 'submit')
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  if (props.tenantId === undefined) return
  try {
    tenant.value = await ops.client.getTenant(props.tenantId)
    plan.value = tenant.value.plan
    grants.value = [...tenant.value.grants]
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
      <div class="form__row">
        <Field id="customer-ref" v-model="customerRef" label="Customer reference" hint="CRM id or contract number, optional" maxlength="100" autocomplete="off" />
        <Field
          id="subdomain"
          v-model="subdomain"
          label="Subdomain"
          hint="Only with CUSTOM_SUBDOMAIN, which then needs one; any other tenant gets a generated one"
          minlength="3"
          maxlength="30"
          pattern="[a-z][a-z0-9\-]{1,28}[a-z0-9]"
          autocomplete="off"
        />
      </div>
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
        <legend>Grants on top of the plan</legend>
        <label v-for="feature in FEATURES" :key="feature" class="choice">
          <input v-model="grants" type="checkbox" :value="feature" :data-testid="`grant-${feature}`" />
          <span class="mono">{{ feature }}</span>
        </label>
      </fieldset>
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
