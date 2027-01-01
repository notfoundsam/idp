<script setup lang="ts">
import { lacksFeature, type UserImport, type UserImportIssue } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, DataList, DescriptionList, Field, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, watch } from 'vue'
import BackLink from '../../../components/BackLink.vue'
import ProblemMessage from '../../../components/ProblemMessage.vue'
import { useConsole } from '../../../context'
import { CONSOLE_TEXTS } from '../../../i18n'
import { useChange } from '../../../queries'
import { GROUPS, hasStatus, journalOf, MAX_IMPORT_BYTES, USER_IMPORT, USERS, useAwaitingLink, useUserImport } from '../../admin'
import { ENTITLEMENTS, useEntitlements, useFeature } from '../../entitlements'
import HubAction from '../../hub/HubAction.vue'

const EXAMPLE = 'email,username,name,groups\nada@example.com,,Ada Lovelace,Sales;Staff\n,00123,Grace Hopper,Factory'

const { admin } = useConsole()
const { t, d, n } = useI18n(CONSOLE_TEXTS)
const queries = useQueryClient()
const entitlements = useEntitlements()
const imports = useFeature('DIRECTORY_IMPORT')
const read = useUserImport()
const latest = computed(() => read.data.value ?? null)
const report = computed(() => latest.value?.report ?? null)
const open = computed(() => latest.value !== null && ['CHECKING', 'READY', 'APPLYING'].includes(latest.value.status))
/** Rows were applied, or are being applied, so the counts tell what happened and not what would. */
const applied = computed(() => latest.value !== null && ['APPLYING', 'DONE', 'CANCELLED'].includes(latest.value.status) && (report.value?.done ?? 0) > 0)
const mailed = computed(() => (report.value === null ? 0 : report.value.newUsers - report.value.overLimit - report.value.newWithoutEmail))

/** Also an import that brought in nobody new leads to the QR codes: those of an earlier one may still wait. */
const ended = computed(() => applied.value && !open.value)
const awaiting = useAwaitingLink(() => ended.value)
const waiting = computed(() => (ended.value ? (awaiting.data.value ?? 0) : 0))
const withoutEmail = computed(() => {
  const count = report.value?.newWithoutEmail ?? 0
  if (latest.value?.status === 'READY') return count > 0 ? t('import.withoutEmail', { count }) : null
  if (!ended.value) return null
  if (count > 0) return t('import.addedWithoutEmail', { count })
  return waiting.value > 0 ? t('users.awaitLink', { count: waiting.value }) : null
})

const file = ref<File | null>(null)
const tooLarge = ref(false)

function picked(event: Event) {
  file.value = (event.target as HTMLInputElement).files?.[0] ?? null
  tooLarge.value = false
}

const upload = useChange((content: File) => admin.uploadUserImport(content), [USER_IMPORT], () => {
  file.value = null
})
/** Another admin was faster, so the page shows their import in place of the form. */
watch(
  () => hasStatus(upload.error.value, 409),
  (running) => {
    if (running) void queries.invalidateQueries({ queryKey: USER_IMPORT })
  },
)

function submit() {
  upload.reset()
  if (file.value === null) return
  tooLarge.value = file.value.size > MAX_IMPORT_BYTES
  if (!tooLarge.value) upload.mutate(file.value)
}

const start = useChange((it: UserImport) => admin.startUserImport(it.id), [USER_IMPORT])
const cancel = useChange((it: UserImport) => admin.cancelUserImport(it.id), [USER_IMPORT])
const confirmed = (change: typeof start) => () => (latest.value === null ? Promise.resolve() : change.mutateAsync(latest.value))

/** The other pages cached who was there before the import moved on. */
watch(
  () => report.value?.done,
  (done, before) => {
    if (done === undefined || before === undefined || done === before) return
    for (const queryKey of [USERS, GROUPS, ENTITLEMENTS]) void queries.invalidateQueries({ queryKey })
  },
)

const refused = computed(() => (lacksFeature(upload.error.value) ? upload.error.value : null))
const statusText = computed(() => {
  const it = latest.value
  if (it === null) return ''
  if (it.reason !== null) return t(`import.reason.${it.reason}` as const)
  return t(`import.status.${it.status}` as const)
})
const variant = computed(() => {
  switch (latest.value?.status) {
    case 'DONE':
      return 'success'
    case 'REFUSED':
      return 'danger'
    case 'CANCELLED':
      return 'warning'
    default:
      return 'info'
  }
})
const progress = computed(() => t('import.progress', { done: n(report.value?.done ?? 0), rows: n(report.value?.rows ?? 0) }))

const columns = computed<DataColumn<UserImportIssue>[]>(() => [
  { key: 'row', label: t('import.row'), value: (it) => n(it.row) },
  {
    key: 'problem',
    label: t('import.problem'),
    value: (it) => {
      const problem = t(`import.problem.${it.problem}` as const)
      return it.group === null ? problem : t('import.problemOfGroup', { problem, group: it.group })
    },
  },
])
</script>

<template>
  <BackLink :to="{ name: 'users' }">{{ t('import.back') }}</BackLink>
  <PageHeader :title="t('import.title')" :description="t('import.description')">
    <template v-if="entitlements.data.value && !imports" #actions>
      <HubAction :label="t('import.upload')" reason="DIRECTORY_IMPORT" variant="primary" />
    </template>
  </PageHeader>

  <div class="console-stack">
    <ProblemMessage :error="read.error.value" />
    <p v-if="read.isPending.value && !read.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>

    <Section v-if="latest" anchor="last" :title="open ? t('import.current') : t('import.last')" :description="t('import.uploadedAt', { at: d(latest.createdAt) })">
      <Banner :variant="variant" data-testid="import-status" :data-status="latest.status">{{ statusText }}</Banner>

      <div v-if="latest.status === 'APPLYING' && report" class="import-progress">
        <progress :value="report.done" :max="report.rows" :aria-label="progress" />
        <span data-testid="import-progress">{{ progress }}</span>
      </div>

      <DescriptionList v-if="report && (latest.status === 'READY' || applied)" data-testid="import-counts">
        <div>
          <dt>{{ applied ? t('import.created') : t('import.toCreate') }}</dt>
          <dd data-testid="import-new">{{ n(report.newUsers) }}</dd>
        </div>
        <div>
          <dt>{{ applied ? t('import.updated') : t('import.toUpdate') }}</dt>
          <dd data-testid="import-known">{{ n(report.knownUsers) }}</dd>
        </div>
        <div>
          <dt>{{ t('import.refusedRows') }}</dt>
          <dd data-testid="import-refused">{{ n(report.refused) }}</dd>
        </div>
        <div v-if="report.newGroups > 0">
          <dt>{{ t('import.newGroups') }}</dt>
          <dd data-testid="import-groups">
            {{ report.groupNames.join(', ') }}
            <template v-if="report.newGroups > report.groupNames.length">
              {{ t('import.more', { count: report.newGroups - report.groupNames.length }) }}
            </template>
          </dd>
        </div>
      </DescriptionList>

      <Banner v-if="latest.status === 'READY' && report && report.overLimit > 0" variant="warning" data-testid="import-over-limit">
        {{ t('import.overLimit', { count: report.overLimit }) }}
      </Banner>
      <Banner v-if="withoutEmail" data-testid="import-without-email">
        {{ withoutEmail }}
        <template v-if="waiting > 0" #actions>
          <RouterLink :to="{ name: 'links' }" data-testid="to-links">{{ t('links.open') }}</RouterLink>
        </template>
      </Banner>

      <div v-if="open" class="console-actions">
        <template v-if="latest.status === 'READY' && entitlements.data.value">
          <ConfirmDialog v-if="imports" :title="t('import.startTitle')" :confirm-label="t('import.startConfirm')" :action="confirmed(start)">
            <template #trigger>
              <Button variant="primary">{{ t('import.start') }}</Button>
            </template>
            <p v-if="mailed > 0">{{ t('import.startConsequence', { count: mailed }) }}</p>
            <p v-if="report && report.newWithoutEmail > 0">{{ t('import.withoutEmail', { count: report.newWithoutEmail }) }}</p>
            <p>{{ t('import.startKnown') }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" :conflict="t('import.movedOn')" />
            </template>
          </ConfirmDialog>
          <HubAction v-else :label="t('import.start')" reason="DIRECTORY_IMPORT" variant="primary" />
        </template>
        <ConfirmDialog :title="t('import.cancelTitle')" :confirm-label="t('import.cancelConfirm')" :action="confirmed(cancel)" danger>
          <template #trigger>
            <Button>{{ t('import.cancel') }}</Button>
          </template>
          <p>{{ t('import.cancelConsequence') }}</p>
          <template #error="{ error }">
            <ProblemMessage :error="error" :conflict="t('import.movedOn')" />
          </template>
        </ConfirmDialog>
      </div>
      <p v-else>
        <RouterLink :to="journalOf({ type: 'USER_IMPORT', id: latest.id })">{{ t('import.journal') }}</RouterLink>
      </p>
    </Section>

    <Section
      v-if="report && report.issues.length > 0"
      :title="t('import.issues')"
      :description="report.issueCount > report.issues.length ? t('import.firstIssues', { shown: n(report.issues.length), all: n(report.issueCount) }) : undefined"
    >
      <DataList
        :label="t('import.issues')"
        :columns="columns"
        :rows="report.issues"
        :row-key="(it) => `${it.row}-${it.group ?? ''}`"
        row-test-id="import-issue"
        :empty-title="t('import.issues')"
      />
    </Section>

    <ProblemMessage v-if="!imports" :error="refused" />
    <Section v-if="read.isSuccess.value && !open && imports" anchor="upload" :title="t('import.upload')" :description="t('import.uploadDescription')">
      <pre class="import-example" :aria-label="t('import.example')" tabindex="0">{{ EXAMPLE }}</pre>
      <ul class="import-rules">
        <li>{{ t('import.ruleColumns') }}</li>
        <li>{{ t('import.ruleUsername') }}</li>
        <li>{{ t('import.ruleZeros') }}</li>
        <li>{{ t('import.ruleKnown') }}</li>
        <li>{{ t('import.ruleGroups') }}</li>
        <li>{{ t('import.ruleNobody') }}</li>
      </ul>
      <form class="console-form" data-testid="users-form" @submit.prevent="submit">
        <Field id="users-file" :label="t('import.file')">
          <template #default="{ control }">
            <input v-bind="control" name="users-file" type="file" accept=".csv,text/csv" required @change="picked" />
          </template>
        </Field>
        <Banner v-if="tooLarge || hasStatus(upload.error.value, 413)" variant="danger">{{ t('import.tooLarge') }}</Banner>
        <Banner v-else-if="hasStatus(upload.error.value, 409)" variant="danger">{{ t('import.running') }}</Banner>
        <ProblemMessage v-else :error="upload.error.value" :rejected="t('import.reason.EMPTY')" />
        <div class="console-actions">
          <Button type="submit" variant="primary" :loading="upload.isPending.value">{{ t('import.check') }}</Button>
        </div>
      </form>
    </Section>
  </div>
</template>

<style scoped>
.import-progress {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  max-width: 32rem;
  font-size: var(--text-sm);
}

.import-progress progress {
  width: 100%;
  accent-color: var(--color-accent);
}

.import-example {
  overflow-x: auto;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
  font-size: var(--text-sm);
}

.import-rules {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding-inline-start: var(--space-4);
}
</style>
