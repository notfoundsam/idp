<script setup lang="ts">
import { lacksFeature, type CreatedDirectoryToken, type DirectoryToken } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DataList, DescriptionList, Dialog, Field, PageHeader, Section, useI18n, type DataColumn, type MenuItem } from '@idp/ui'
import { computed, ref, watch } from 'vue'
import DangerRow from '../../components/DangerRow.vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import { DIRECTORY, GROUPS, journalOf, useDirectory, USERS } from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import { noticeText, useAdminStore, type AdminNotice } from '../store'
import { useRouter } from 'vue-router'

/** How long a token may live, in days. */
const LIFETIMES = [90, 180, 365] as const

const { admin, browser } = useConsole()
const { t, d, n } = useI18n(CONSOLE_TEXTS)
const router = useRouter()
const store = useAdminStore()
const directory = useDirectory()
const entitlements = useEntitlements()
const connects = useFeature('DIRECTORY_IMPORT')
const notice = ref<AdminNotice | null>(null)
const address = computed(() => `https://${browser.host}/api/scim/v2`)
const connected = computed(() => {
  const read = directory.data.value
  return read !== undefined && (read.tokens.length > 0 || read.users > 0 || read.groups > 0)
})

const creating = ref(false)
const name = ref('')
const days = ref<number>(LIFETIMES[2])
/** The value is only in this answer, and gone once the admin closes it. */
const created = ref<CreatedDirectoryToken | null>(null)
const create = useChange(
  () => admin.createDirectoryToken({ name: name.value, days: days.value }),
  [DIRECTORY],
  (token) => {
    created.value = token
    creating.value = false
  },
)

function submit() {
  notice.value = null
  create.mutate(undefined)
}

watch(creating, (open) => {
  if (!open) return
  create.reset()
  created.value = null
  name.value = ''
  days.value = LIFETIMES[2]
})
watch(
  () => store.refusal,
  (refusal) => {
    if (refusal !== null) creating.value = false
  },
)
const refused = computed(() => (lacksFeature(create.error.value) ? create.error.value : null))

const revoking = ref<DirectoryToken | null>(null)
const confirmingRevocation = computed({
  get: () => revoking.value !== null,
  set: (open) => {
    if (!open) revoking.value = null
  },
})
const revoke = useChange((token: DirectoryToken) => admin.revokeDirectoryToken(token.id), [DIRECTORY], () => {
  if (revoking.value !== null) notice.value = { key: 'notice.tokenRevoked', name: revoking.value.name }
  created.value = null
})

function confirmRevocation() {
  notice.value = null
  return revoking.value === null ? Promise.resolve() : revoke.mutateAsync(revoking.value)
}

const disconnect = useChange(() => admin.disconnectDirectory(), [DIRECTORY, USERS, GROUPS], () => {
  notice.value = { key: 'notice.directoryDisconnected' }
  created.value = null
})

function confirmDisconnection() {
  notice.value = null
  return disconnect.mutateAsync(undefined)
}

const ended = (token: DirectoryToken) => new Date(token.expiresAt).getTime() <= Date.now()

const columns = computed<DataColumn<DirectoryToken>[]>(() => [
  { key: 'name', label: t('directory.tokenName') },
  { key: 'lastUsed', label: t('directory.lastUsed'), nowrap: true, value: (it) => (it.lastUsedAt === null ? t('directory.neverUsed') : d(it.lastUsedAt)) },
  { key: 'expires', label: t('directory.expires') },
])

const actionsOf = (token: DirectoryToken): MenuItem[] => [
  { label: t('directory.tokenJournal'), select: () => void router.push(journalOf({ type: 'DIRECTORY_TOKEN', id: token.id })) },
  {
    label: t('directory.revoke'),
    danger: true,
    select: () => {
      revoking.value = token
    },
  },
]
</script>

<template>
  <PageHeader :title="t('nav.directory')" :description="t('directory.description')">
    <template v-if="entitlements.data.value" #actions>
      <HubAction v-if="!connects" :label="t('directory.create')" reason="DIRECTORY_IMPORT" variant="primary" />
      <Dialog v-else v-model:open="creating" :title="t('directory.create')" :description="t('directory.createDescription')">
        <template #trigger>
          <Button variant="primary">{{ t('directory.create') }}</Button>
        </template>
        <form class="console-form" data-testid="token-form" @submit.prevent="submit">
          <Field id="token-name" v-model="name" :label="t('directory.tokenName')" name="token-name" maxlength="100" autocomplete="off" required />
          <Field id="token-days" :label="t('directory.lifetime')">
            <template #default="{ control }">
              <select v-bind="control" v-model="days" name="token-days">
                <option v-for="option in LIFETIMES" :key="option" :value="option">{{ t('directory.days', { count: option }) }}</option>
              </select>
            </template>
          </Field>
          <ProblemMessage :error="create.error.value" :rejected="t('refused.directoryToken')" />
          <div class="console-actions">
            <Button type="submit" variant="primary" :loading="create.isPending.value">{{ t('directory.createSubmit') }}</Button>
          </div>
        </form>
      </Dialog>
    </template>
  </PageHeader>

  <div class="console-stack">
    <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>
    <ProblemMessage v-if="!creating" :error="refused" />

    <Section v-if="created" :title="t('directory.created')" :description="t('directory.createdDescription')" class="new-token">
      <code class="directory-value" data-testid="new-token">{{ created.token }}</code>
      <div class="console-actions">
        <Button variant="primary" @click="created = null">{{ t('directory.saved') }}</Button>
      </div>
    </Section>

    <Section :title="t('directory.setup')" :description="t('directory.setupDescription')">
      <DescriptionList>
        <div>
          <dt>{{ t('directory.address') }}</dt>
          <dd><code class="directory-value" data-testid="scim-address">{{ address }}</code></dd>
        </div>
        <div v-if="directory.data.value">
          <dt>{{ t('directory.managed') }}</dt>
          <dd data-testid="managed-counts">
            {{ t('directory.managedCounts', { users: n(directory.data.value.users), groups: n(directory.data.value.groups) }) }}
          </dd>
        </div>
      </DescriptionList>
    </Section>

    <Section anchor="tokens" :title="t('directory.tokens')">
      <ProblemMessage :error="directory.error.value" />
      <p v-if="directory.isPending.value && !directory.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <DataList
        v-if="directory.data.value"
        :label="t('directory.tokens')"
        :columns="columns"
        :rows="directory.data.value.tokens"
        :row-key="(it) => it.id"
        :row-name="(it) => it.name"
        :actions="actionsOf"
        row-test-id="directory-token"
        :empty-title="t('directory.noTokens')"
        empty-test-id="no-directory-tokens"
      >
        <template #cell-name="{ row }">{{ row.name }}</template>
        <template #cell-expires="{ row }">
          <Badge v-if="ended(row)" variant="danger">{{ t('directory.ended') }}</Badge>
          <template v-else>{{ d(row.expiresAt) }}</template>
        </template>
      </DataList>
    </Section>

    <Section v-if="connected" anchor="danger" :title="t('page.dangerZone')" danger>
      <DangerRow :description="t('directory.disconnectDescription')">
        <ConfirmDialog :title="t('directory.disconnectTitle')" :confirm-label="t('directory.disconnectConfirm')" :action="confirmDisconnection" danger>
          <template #trigger>
            <Button variant="danger">{{ t('directory.disconnect') }}</Button>
          </template>
          <p>{{ t('directory.disconnectConsequence') }}</p>
          <template #error="{ error }">
            <ProblemMessage :error="error" />
          </template>
        </ConfirmDialog>
      </DangerRow>
    </Section>
  </div>

  <ConfirmDialog
    v-model:open="confirmingRevocation"
    :title="t('directory.revokeTitle', { name: revoking?.name ?? '' })"
    :confirm-label="t('directory.revokeConfirm')"
    :action="confirmRevocation"
    danger
  >
    <p>{{ t('directory.revokeConsequence') }}</p>
    <template #error="{ error }">
      <ProblemMessage :error="error" />
    </template>
  </ConfirmDialog>
</template>

<style scoped>
.new-token {
  border-color: var(--color-success-border);
}

.directory-value {
  overflow-wrap: anywhere;
}
</style>
