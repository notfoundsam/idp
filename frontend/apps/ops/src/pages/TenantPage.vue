<script setup lang="ts">
import type { OpsTenant } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DescriptionList, PageHeader, Section } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { problemOf } from '../api'
import EntitlementsTable from '../components/EntitlementsTable.vue'
import { useOps } from '../context'
import { statusVariant, timeOf } from '../format'

const props = defineProps<{ id: string }>()
const { ops, open } = useOps()

const tenant = ref<OpsTenant | null>(null)
const problem = ref<string | null>(null)

const status = computed(() => tenant.value?.status)
const held = computed(() =>
  tenant.value === null ? [] : [{ label: 'Set by operators', entitlements: { plan: tenant.value.plan, grants: tenant.value.grants, overrides: tenant.value.overrides } }],
)

async function load() {
  try {
    tenant.value = await ops.client.getTenant(props.id)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
}

/** Suspending, resuming and offboarding apply at once, without approvals, and the page reads the tenant anew after each. */
async function act(action: (id: string) => Promise<unknown>) {
  await action(props.id)
  await load()
}

onMounted(load)
</script>

<template>
  <p><RouterLink :to="{ name: 'requests' }">← Tenant requests</RouterLink></p>
  <Banner v-if="problem" variant="danger" data-testid="tenant-problem">{{ problem }}</Banner>
  <p v-else-if="tenant === null" class="muted">Loading…</p>
  <template v-else>
    <PageHeader :title="tenant.name">
      <template #meta>
        <Badge :variant="statusVariant(tenant.status)" data-testid="tenant-status">{{ tenant.status }}</Badge>
      </template>
    </PageHeader>
    <Section title="State">
      <DescriptionList>
        <div><dt>Id</dt><dd class="mono">{{ tenant.id }}</dd></div>
        <div v-if="tenant.provisioningStep !== null"><dt>Provisioning step</dt><dd class="mono">{{ tenant.provisioningStep }}</dd></div>
        <div v-if="tenant.offboardingAfter !== null">
          <dt>Deleted after</dt>
          <dd data-testid="tenant-offboarding-after">{{ timeOf(tenant.offboardingAfter) }}</dd>
        </div>
        <div><dt>Features in effect</dt><dd class="mono">{{ tenant.entitlements.features.join(', ') || 'none' }}</dd></div>
        <div><dt>MAX_USERS in effect</dt><dd>{{ tenant.entitlements.limits.MAX_USERS ?? 'unlimited' }}</dd></div>
      </DescriptionList>
    </Section>
    <Section title="Entitlements">
      <EntitlementsTable :columns="held" />
      <template #actions>
        <Button
          v-if="status === 'ACTIVE' || status === 'SUSPENDED'"
          :disabled="!open"
          data-testid="request-entitlements"
          @click="$router.push({ name: 'new-entitlements', params: { tenantId: tenant.id } })"
        >
          Request other entitlements
        </Button>
        <Button v-if="status === 'ACTIVE'" :disabled="!open" data-testid="request-reinvite" @click="$router.push({ name: 'new-reinvite', params: { tenantId: tenant.id } })">
          Request an admin invitation
        </Button>
      </template>
    </Section>
    <Section title="Lifecycle" danger>
      <div class="actions">
        <ConfirmDialog v-if="status === 'ACTIVE'" title="Suspend this tenant?" confirm-label="Suspend" :action="() => act(ops.client.suspendTenant)" danger>
          <template #trigger><Button variant="danger" data-testid="suspend">Suspend</Button></template>
          Its users can no longer log in, and its apps get no assertions, until an operator resumes it.
          <template #error="{ error }"><p role="alert">{{ problemOf(error, 'tenant') }}</p></template>
        </ConfirmDialog>
        <ConfirmDialog v-if="status === 'SUSPENDED'" title="Resume this tenant?" confirm-label="Resume" :action="() => act(ops.client.resumeTenant)">
          <template #trigger><Button variant="primary" data-testid="resume">Resume</Button></template>
          Its users can log in again.
          <template #error="{ error }"><p role="alert">{{ problemOf(error, 'tenant') }}</p></template>
        </ConfirmDialog>
        <ConfirmDialog v-if="status === 'SUSPENDED'" title="Offboard this tenant?" confirm-label="Start offboarding" :action="() => act(ops.client.offboardTenant)" danger>
          <template #trigger><Button variant="danger" data-testid="offboard">Offboard</Button></template>
          After the waiting period its key is destroyed, which makes every copy of its data unreadable, backups included. Until then
          offboarding can be cancelled. The subdomain stays taken.
          <template #error="{ error }"><p role="alert">{{ problemOf(error, 'tenant') }}</p></template>
        </ConfirmDialog>
        <ConfirmDialog
          v-if="status === 'OFFBOARDING'"
          title="Cancel the offboarding?"
          confirm-label="Cancel offboarding"
          :action="() => act(ops.client.cancelOffboarding)"
        >
          <template #trigger><Button variant="primary" data-testid="cancel-offboarding">Cancel offboarding</Button></template>
          The tenant stays suspended. Resuming it is a separate action.
          <template #error="{ error }"><p role="alert">{{ problemOf(error, 'tenant') }}</p></template>
        </ConfirmDialog>
        <p v-if="status !== 'ACTIVE' && status !== 'SUSPENDED' && status !== 'OFFBOARDING'" class="muted" data-testid="no-lifecycle">
          Nothing to do in this state.
        </p>
      </div>
    </Section>
  </template>
</template>

<style scoped src="./page.css"></style>
