<script setup lang="ts">
import type { OpsPasskey } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DataList, Field, PageHeader, Section, type DataColumn } from '@idp/ui'
import { onMounted, ref } from 'vue'
import { problemOf } from '../api'
import PasskeysUnsupportedBanner from '../components/PasskeysUnsupportedBanner.vue'
import { useOps } from '../context'
import { timeOf } from '../format'

const { ops, session } = useOps()

const passkeys = ref<OpsPasskey[] | null>(null)
const problem = ref<string | null>(null)
const label = ref('')
const adding = ref(false)
const addProblem = ref<string | null>(null)
const added = ref(false)

const columns: DataColumn<OpsPasskey>[] = [
  { key: 'label', label: 'Name', value: (it) => it.label ?? 'Unnamed passkey' },
  { key: 'created', label: 'Added', value: (it) => timeOf(it.createdAt) },
  { key: 'used', label: 'Last used', value: (it) => timeOf(it.lastUsedAt) },
  { key: 'synced', label: 'Synced' },
]

async function load() {
  try {
    passkeys.value = (await ops.client.listOwnPasskeys()).passkeys
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
}

async function add() {
  adding.value = true
  addProblem.value = null
  added.value = false
  try {
    await ops.addPasskey(label.value, session.value.id)
    label.value = ''
    added.value = true
    await load()
  } catch (error) {
    addProblem.value = problemOf(error, 'passkey')
  } finally {
    adding.value = false
  }
}

/** The passkey a menu chose to remove, confirmed in a dialog. The last one has no menu: it is the only way back in. */
const removing = ref<OpsPasskey | null>(null)

async function remove() {
  if (removing.value === null) return
  await ops.client.removeOwnPasskey(removing.value.id)
  await load()
}

const actionsOf = (passkey: OpsPasskey) =>
  (passkeys.value?.length ?? 0) > 1 ? [{ label: 'Remove', danger: true, select: () => (removing.value = passkey) }] : []

onMounted(load)
</script>

<template>
  <PageHeader title="My passkeys" description="The passkeys you log in to ops with. The last one cannot be removed." />
  <Banner v-if="problem" variant="danger" data-testid="passkeys-problem">{{ problem }}</Banner>
  <p v-else-if="passkeys === null" class="muted">Loading…</p>
  <Section v-else title="Passkeys">
    <DataList
      label="My passkeys"
      :columns="columns"
      :rows="passkeys"
      :row-key="(it) => it.id"
      :row-name="(it) => it.label ?? 'Unnamed passkey'"
      :actions="actionsOf"
      row-test-id="passkey-row"
      empty-title="No passkeys"
    >
      <template #cell-synced="{ row }">
        <Badge :variant="row.backedUp ? 'accent' : 'neutral'">{{ row.backedUp ? 'Synced' : 'This device' }}</Badge>
      </template>
    </DataList>
    <p v-if="passkeys.length === 1" class="muted" data-testid="last-passkey">This is your only passkey, so it cannot be removed.</p>
  </Section>
  <Section title="Add a passkey" description="You confirm with a passkey you hold first, then create the new one.">
    <form class="form" @submit.prevent="add">
      <PasskeysUnsupportedBanner v-if="!ops.supportsPasskeys" />
      <Banner v-if="addProblem" variant="danger" data-testid="add-passkey-problem">{{ addProblem }}</Banner>
      <Banner v-if="added" variant="success" data-testid="passkey-added">The passkey is added.</Banner>
      <Field id="passkey-label" v-model="label" label="Name of the passkey" hint="Optional, such as the device it lives on" maxlength="80" autocomplete="off" />
      <div class="actions">
        <Button type="submit" variant="primary" :loading="adding" :disabled="!ops.supportsPasskeys" data-testid="add-passkey">Add a passkey</Button>
      </div>
    </form>
  </Section>
  <ConfirmDialog
    :open="removing !== null"
    :title="`Remove ${removing?.label ?? 'this passkey'}?`"
    confirm-label="Remove"
    :action="remove"
    danger
    @update:open="(open) => { if (!open) removing = null }"
  >
    <p>It no longer logs in to ops, and every other session of yours ends.</p>
    <p data-testid="approvals-voided">
      If you are an approver, every approval you gave to a change or request that waits or is scheduled stops counting: approve
      the waiting ones again, or a scheduled one may fail at its time.
    </p>
    <template #error="{ error }"><Banner variant="danger">{{ problemOf(error, 'passkey') }}</Banner></template>
  </ConfirmDialog>
</template>

<style scoped src="./page.css"></style>
