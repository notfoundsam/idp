<script setup lang="ts">
import { lacksFeature, type AccountProblem, type ProvisioningConnection } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, DataList, DescriptionList, Dialog, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, toRef, watch } from 'vue'
import BackLink from '../../../components/BackLink.vue'
import DangerRow from '../../../components/DangerRow.vue'
import ProblemMessage from '../../../components/ProblemMessage.vue'
import { useConsole } from '../../../context'
import { CONSOLE_TEXTS } from '../../../i18n'
import { useChange } from '../../../queries'
import { hasStatus, journalOf, provisioningKey, useProvisioning, useServiceProvider } from '../../admin'
import { useEntitlements, useFeature } from '../../entitlements'
import HubAction from '../../hub/HubAction.vue'
import ActivateDialog from './ActivateDialog.vue'
import ConnectionForm from './ConnectionForm.vue'

const props = defineProps<{ id: string }>()
const { admin } = useConsole()
const { t, d, n } = useI18n(CONSOLE_TEXTS)
const id = toRef(props, 'id')
const provider = useServiceProvider(id)
const service = computed(() => provider.data.value?.serviceProvider)
const read = useProvisioning(id)
const queries = useQueryClient()
const connection = computed(() => read.data.value?.connection ?? null)
/** Where the accounts go says an admin, or the platform for one of its products, or nobody for a product that takes none. */
const address = computed(() => read.data.value?.address ?? 'ADMIN')
const people = computed(() => read.data.value?.people ?? 0)
const entitlements = useEntitlements()
const provisions = useFeature('OUTBOUND_SCIM')

type State = 'UNAVAILABLE' | 'CHECKING' | 'FAILED' | 'READY' | 'PAUSED' | 'BROKEN' | 'WORKING' | 'DONE'

const state = computed<State | null>(() => {
  const it = connection.value
  if (it === null) return null
  if (address.value === 'NONE') return 'UNAVAILABLE'
  // Nobody typed the address of a product, so its first sync tries it.
  const typed = address.value === 'ADMIN'
  if (typed && it.checkedAt === null && it.problem === null) return 'CHECKING'
  if (it.enabled) return it.problem !== null ? 'BROKEN' : it.working ? 'WORKING' : 'DONE'
  if (typed && it.checkedAt === null) return 'FAILED'
  return !typed || it.accounts > 0 || it.syncedAt !== null ? 'PAUSED' : 'READY'
})
const VARIANTS = { UNAVAILABLE: 'warning', CHECKING: 'info', FAILED: 'danger', READY: 'info', PAUSED: 'warning', BROKEN: 'danger', WORKING: 'info', DONE: 'success' } as const

/** What the service did, said of the whole service. A single refused account reads otherwise. */
const problem = computed(() => {
  const it = connection.value?.problem ?? null
  if (it === null) return ''
  // Its admin cannot mend a product, so the reason would only puzzle them.
  if (address.value !== 'ADMIN') return t('provisioning.productFails')
  return it === 'REFUSED' || it === 'CONFLICT' || it === 'NOT_DELETED' ? t('provisioning.refusesAll') : t(`provisioning.problem.${it}` as const)
})
const statusText = computed(() => {
  switch (state.value) {
    case null:
      return ''
    case 'BROKEN':
      return t('provisioning.status.BROKEN', { problem: problem.value, since: d(connection.value?.problemSince ?? '') })
    case 'FAILED':
      return t('provisioning.status.FAILED', { problem: problem.value })
    default:
      return t(`provisioning.status.${state.value}` as const)
  }
})

const key = () => [provisioningKey(props.id)]
const changing = ref(false)
const connect = useChange((request: ProvisioningConnection) => admin.connectProvisioning(props.id, request), key, () => {
  changing.value = false
})
const check = useChange(() => admin.checkProvisioning(props.id), key)
const activate = useChange(() => admin.activateProvisioning(props.id), key)
const pause = useChange(() => admin.pauseProvisioning(props.id), key)
const sync = useChange(() => admin.syncProvisioning(props.id), key)
const remove = useChange(() => admin.removeProvisioning(props.id), key)

function openChange(open: boolean) {
  if (open) connect.reset()
  changing.value = open
}

/** Another admin was faster, so the page shows what they left. */
const stale = computed(() => [activate, sync].some((it) => hasStatus(it.error.value, 409)))
watch(stale, (now) => {
  if (now) void queries.invalidateQueries({ queryKey: provisioningKey(props.id) })
})

const refused = computed(() => [connect, check, activate, sync].map((it) => it.error.value).find(lacksFeature) ?? null)

const columns = computed<DataColumn<AccountProblem>[]>(() => [
  { key: 'user', label: t('provisioning.user') },
  { key: 'problem', label: t('provisioning.what'), value: (it) => t(`provisioning.problem.${it.problem}` as const) },
])
</script>

<template>
  <BackLink :to="{ name: 'service-provider', params: { id } }">{{ t('provisioning.back') }}</BackLink>
  <Banner v-if="hasStatus(read.error.value, 404)" variant="danger" data-testid="no-such-service-provider">{{ t('service.missing') }}</Banner>
  <template v-else>
    <PageHeader :title="t('provisioning.title')" :description="service ? t('provisioning.description', { name: service.name }) : undefined">
      <template v-if="entitlements.data.value && !provisions && connection === null && address !== 'NONE'" #actions>
        <HubAction :label="t(address === 'ADMIN' ? 'provisioning.connect' : 'provisioning.activate')" reason="OUTBOUND_SCIM" variant="primary" />
      </template>
    </PageHeader>

    <div class="console-stack">
      <ProblemMessage :error="read.error.value" />
      <p v-if="read.isPending.value && !read.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <ProblemMessage v-if="!provisions" :error="refused" />

      <Section v-if="read.isSuccess.value && connection === null && address === 'NONE'" :title="t('provisioning.about')">
        <p data-testid="provisioning-none">{{ t('provisioning.takesNone') }}</p>
      </Section>
      <Section v-else-if="read.isSuccess.value && connection === null" anchor="about" :title="t('provisioning.about')" :description="t(address === 'ADMIN' ? 'provisioning.aboutDescription' : 'provisioning.aboutProduct')">
        <ul class="provisioning-rules">
          <li>{{ t('provisioning.ruleWho', { count: people }) }}</li>
          <li>{{ t(address === 'ADMIN' ? 'provisioning.ruleData' : 'provisioning.ruleDataProduct') }}</li>
          <li>{{ t('provisioning.ruleLeave') }}</li>
          <li>{{ t('provisioning.ruleErase') }}</li>
        </ul>
        <ActivateDialog v-if="provisions && address === 'PRODUCT'" :people="people" :action="() => activate.mutateAsync(undefined)" />
        <ConnectionForm v-else-if="provisions" url="" :error="connect.error.value" :pending="connect.isPending.value" @save="(it) => connect.mutate(it)" />
      </Section>

      <Section v-if="connection" anchor="connection" :title="t('provisioning.connection')">
        <Banner :variant="VARIANTS[state ?? 'CHECKING']" data-testid="provisioning-status" :data-status="state">{{ statusText }}</Banner>
        <DescriptionList>
          <div v-if="address === 'ADMIN'">
            <dt>{{ t('provisioning.url') }}</dt>
            <dd><code class="provisioning-value" data-testid="provisioning-url">{{ connection.url }}</code></dd>
          </div>
          <div>
            <dt>{{ t('provisioning.accounts') }}</dt>
            <dd data-testid="provisioning-accounts">{{ t('provisioning.accountsOf', { accounts: n(connection.accounts), people: n(people) }) }}</dd>
          </div>
          <div>
            <dt>{{ t('provisioning.synced') }}</dt>
            <dd data-testid="provisioning-synced">{{ connection.syncedAt === null ? t('provisioning.neverSynced') : d(connection.syncedAt) }}</dd>
          </div>
        </DescriptionList>

        <div v-if="entitlements.data.value" class="console-actions">
          <template v-if="provisions">
            <ActivateDialog v-if="state === 'READY' || state === 'PAUSED'" :people="people" :action="() => activate.mutateAsync(undefined)" />
            <Button v-if="address === 'ADMIN' && state !== 'CHECKING' && state !== 'WORKING'" :loading="check.isPending.value" @click="check.mutate(undefined)">{{ t('provisioning.check') }}</Button>
            <Button v-if="connection.enabled && state !== 'WORKING' && state !== 'UNAVAILABLE'" :loading="sync.isPending.value" @click="sync.mutate(undefined)">{{ t('provisioning.sync') }}</Button>
            <Dialog v-if="address === 'ADMIN'" :open="changing" :title="t('provisioning.change')" :description="t('provisioning.changeDescription')" @update:open="openChange">
              <template #trigger>
                <Button>{{ t('provisioning.change') }}</Button>
              </template>
              <ConnectionForm :url="connection.url ?? ''" :error="connect.error.value" :pending="connect.isPending.value" @save="(it) => connect.mutate(it)" />
            </Dialog>
          </template>
          <HubAction v-else-if="!connection.enabled && address !== 'NONE'" :label="t('provisioning.activate')" reason="OUTBOUND_SCIM" variant="primary" />
          <ConfirmDialog
            v-if="connection.enabled"
            :title="t('provisioning.pauseTitle')"
            :confirm-label="t('provisioning.pauseConfirm')"
            :action="() => pause.mutateAsync(undefined)"
            danger
          >
            <template #trigger>
              <Button>{{ t('provisioning.pause') }}</Button>
            </template>
            <p>{{ t('provisioning.pauseConsequence') }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" />
            </template>
          </ConfirmDialog>
        </div>
        <Banner v-if="entitlements.data.value && !provisions && connection.enabled" variant="warning" data-testid="provisioning-unpaid">{{ t('provisioning.unpaid') }}</Banner>
        <Banner v-if="stale" variant="danger">{{ t('provisioning.movedOn') }}</Banner>
        <ProblemMessage v-else :error="check.error.value ?? sync.error.value" />
        <p>
          <RouterLink :to="journalOf({ type: 'SERVICE_PROVIDER', id })">{{ t('services.journal') }}</RouterLink>
        </p>
      </Section>

      <Section
        v-if="connection && connection.problems.length > 0"
        :title="t('provisioning.problems')"
        :description="
          connection.problemCount > connection.problems.length
            ? t('import.firstIssues', { shown: n(connection.problems.length), all: n(connection.problemCount) })
            : t('provisioning.problemsDescription')
        "
      >
        <DataList
          :label="t('provisioning.problems')"
          :columns="columns"
          :rows="connection.problems"
          :row-key="(it) => it.userId"
          row-test-id="provisioning-problem"
          :empty-title="t('provisioning.problems')"
        >
          <template #cell-user="{ row }">
            <RouterLink :to="{ name: 'user', params: { id: row.userId } }">{{ row.userId }}</RouterLink>
          </template>
        </DataList>
      </Section>

      <Section v-if="connection" anchor="danger" :title="t('page.dangerZone')" danger>
        <DangerRow :description="t(address === 'ADMIN' ? 'provisioning.removeDescription' : 'provisioning.removeProduct')">
          <ConfirmDialog
            :title="t('provisioning.removeTitle')"
            :confirm-label="t('provisioning.removeConfirm')"
            :action="() => remove.mutateAsync(undefined)"
            danger
          >
            <template #trigger>
              <Button variant="danger">{{ t('provisioning.remove') }}</Button>
            </template>
            <p>{{ t('provisioning.removeConsequence') }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" />
            </template>
          </ConfirmDialog>
        </DangerRow>
      </Section>
    </div>
  </template>
</template>

<style scoped>
.provisioning-rules {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding-inline-start: var(--space-5);
}

.provisioning-value {
  overflow-wrap: anywhere;
}
</style>
