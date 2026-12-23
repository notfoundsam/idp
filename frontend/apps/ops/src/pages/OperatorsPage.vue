<script setup lang="ts">
import type { OpsOperator, OpsOperatorChange } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DataList, Dialog, Field, PageHeader, Section, type DataColumn } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { problemOf } from '../api'
import { useOps } from '../context'
import { changeKindOf, changeSubjectOf, pendingFirst, progressOf, statusVariant, timeOf, whoOf } from '../format'

const { ops, session, open } = useOps()
const router = useRouter()

const operators = ref<OpsOperator[] | null>(null)
const changes = ref<OpsOperatorChange[] | null>(null)
const problem = ref<string | null>(null)

const ADDED_VIA = new Map([
  ['BREAK_GLASS', 'Break-glass'],
  ['REQUEST', 'Operator change'],
])

const operatorColumns: DataColumn<OpsOperator>[] = [
  { key: 'name', label: 'Name', value: (it) => it.displayName },
  { key: 'email', label: 'Email', value: (it) => it.email },
  { key: 'status', label: 'Status' },
  { key: 'approver', label: 'Approver', value: (it) => (it.approver ? `Since ${timeOf(it.approverSince)}` : '—') },
  { key: 'via', label: 'Added by', value: (it) => ADDED_VIA.get(it.addedVia) ?? it.addedVia },
  { key: 'invited', label: 'Invited until', value: (it) => (it.status === 'INVITED' ? timeOf(it.invitedUntil) : '—') },
  { key: 'created', label: 'Since', value: (it) => timeOf(it.createdAt) },
]

const changeColumns: DataColumn<OpsOperatorChange>[] = [
  { key: 'status', label: 'Status' },
  { key: 'kind', label: 'Kind', value: (it) => changeKindOf(it.kind) },
  { key: 'subject', label: 'Operator' },
  { key: 'author', label: 'Author', value: (it) => whoOf(it.author, it.authorName) },
  { key: 'approvals', label: 'Approvals', value: progressOf },
  { key: 'created', label: 'Submitted', value: (it) => timeOf(it.createdAt) },
]

async function load() {
  try {
    const [listed, submitted] = await Promise.all([ops.client.listOperators(), ops.client.listOperatorChanges()])
    operators.value = listed.operators
    changes.value = pendingFirst(submitted.changes)
  } catch (error) {
    problem.value = problemOf(error, 'load')
  }
}

const adding = ref(false)
const displayName = ref('')
const email = ref('')
const busy = ref(false)
const addProblem = ref<string | null>(null)

async function submitted(id: string) {
  await router.push({ name: 'operator-change', params: { id } })
}

async function add() {
  busy.value = true
  addProblem.value = null
  try {
    const created = await ops.client.submitOperatorChange({ kind: 'ADD', displayName: displayName.value.trim(), email: email.value.trim() })
    adding.value = false
    await submitted(created.id)
  } catch (error) {
    addProblem.value = problemOf(error, 'submit')
  } finally {
    busy.value = false
  }
}

type TargetKind = Exclude<OpsOperatorChange['kind'], 'ADD'>

/** The operator a change of every kind but `ADD` is about, chosen from the menu of its row and confirmed in a dialog. */
const target = ref<{ kind: TargetKind; operator: OpsOperator } | null>(null)
const confirming = computed({
  get: () => target.value !== null,
  set: (open) => {
    if (!open) target.value = null
  },
})

async function submitTarget() {
  const chosen = target.value
  if (chosen === null) return
  const created = await ops.client.submitOperatorChange({ kind: chosen.kind, operatorId: chosen.operator.id })
  await submitted(created.id)
}

const QUESTIONS = new Map<TargetKind, (name: string) => string>([
  ['REENROL', (name) => `Ask to re-enrol ${name}?`],
  ['REMOVE', (name) => `Ask to remove ${name}?`],
  ['GRANT_APPROVER', (name) => `Ask to make ${name} an approver?`],
  ['REVOKE_APPROVER', (name) => `Ask to revoke ${name} as an approver?`],
])

/** Submitting waits for the working hours, so outside them every item of the menu is there but disabled. */
function actionsOf(operator: OpsOperator) {
  if (operator.status === 'REMOVED') return []
  const ask = (label: string, kind: TargetKind, danger = false) => ({
    label,
    danger,
    disabled: !open.value,
    select: () => (target.value = { kind, operator }),
  })
  const approver = operator.approver
    ? [ask('Revoke approver', 'REVOKE_APPROVER', true)]
    : operator.status === 'ACTIVE'
      ? [ask('Make approver', 'GRANT_APPROVER')]
      : []
  return [ask('Re-enrol', 'REENROL'), ...approver, ask('Remove', 'REMOVE', true)]
}

onMounted(load)
</script>

<template>
  <PageHeader title="Operators" description="Who is an operator changes only by an operator change, which other operators approve.">
    <template #actions>
      <Dialog v-model:open="adding" title="Add an operator" description="The enrolment link goes to this address after the last approval.">
        <template #trigger>
          <Button variant="primary" :disabled="!open" data-testid="add-operator">Add an operator</Button>
        </template>
        <form id="add-form" class="form" @submit.prevent="add">
          <Banner v-if="addProblem" variant="danger" data-testid="add-problem">{{ addProblem }}</Banner>
          <Field id="display-name" v-model="displayName" label="Display name" maxlength="80" required autocomplete="off" />
          <Field id="email" v-model="email" label="Email" type="email" maxlength="254" required autocomplete="off" />
        </form>
        <template #actions>
          <Button type="submit" form="add-form" variant="primary" :loading="busy" data-testid="submit-add">Submit for approval</Button>
        </template>
      </Dialog>
    </template>
  </PageHeader>
  <Banner v-if="problem" variant="danger" data-testid="operators-problem">{{ problem }}</Banner>
  <p v-else-if="operators === null || changes === null" class="muted">Loading…</p>
  <template v-else>
    <Section title="Operators">
      <DataList
        label="Operators"
        :columns="operatorColumns"
        :rows="operators"
        :row-key="(it) => it.id"
        :row-name="(it) => it.displayName"
        :row-status="(it) => it.status"
        :current-row="(it) => it.id === session.id"
        :actions="actionsOf"
        row-test-id="operator-row"
        empty-title="No operators"
      >
        <template #cell-status="{ row }">
          <Badge :variant="statusVariant(row.status)">{{ row.status }}</Badge>
        </template>
        <template #cell-approver="{ row }">
          <span v-if="row.approver" class="approver" data-testid="approver">
            <Badge variant="accent">Approver</Badge>
            <span class="muted">since {{ timeOf(row.approverSince) }}</span>
          </span>
          <span v-else class="muted">—</span>
        </template>
      </DataList>
    </Section>
    <Section title="Operator changes" description="Every waiting change first, then the newest decided ones.">
      <DataList
        label="Operator changes"
        :columns="changeColumns"
        :rows="changes"
        :row-key="(it) => it.id"
        :row-status="(it) => it.status"
        row-test-id="change-row"
        empty-title="No operator changes yet"
        empty-test-id="no-changes"
      >
        <template #cell-status="{ row }">
          <Badge :variant="statusVariant(row.status)">{{ row.status }}</Badge>
        </template>
        <template #cell-subject="{ row }">
          <RouterLink :to="{ name: 'operator-change', params: { id: row.id } }" data-testid="change-link">{{ changeSubjectOf(row) }}</RouterLink>
        </template>
      </DataList>
    </Section>
  </template>
  <ConfirmDialog
    v-model:open="confirming"
    :title="target === null ? '' : (QUESTIONS.get(target.kind)?.(target.operator.displayName) ?? '')"
    confirm-label="Submit for approval"
    :action="submitTarget"
    :danger="target?.kind === 'REMOVE' || target?.kind === 'REVOKE_APPROVER'"
  >
    <template v-if="target?.kind === 'REMOVE'">
      Once it takes effect, after the last approval and the delay, the operator can no longer log in: their passkeys go and their
      sessions end.
    </template>
    <template v-else-if="target?.kind === 'GRANT_APPROVER'">
      It needs every other active approver, and at least as many approvals as ops asks for. Once it takes effect, after the delay,
      {{ target.operator.displayName }} approves tenant requests and operator changes.
    </template>
    <template v-else-if="target?.kind === 'REVOKE_APPROVER'">
      Once it takes effect, after the last approval and the delay, {{ target.operator.displayName }} no longer approves, and their
      approvals of waiting requests and changes stop counting.
    </template>
    <template v-else>
      Once it takes effect, after the last approval and the delay, the passkeys of the operator go, their sessions end, and a new
      enrolment link goes to {{ target?.operator.email }}.
    </template>
    <template #error="{ error }"><p role="alert">{{ problemOf(error, 'submit') }}</p></template>
  </ConfirmDialog>
</template>

<style scoped src="./page.css"></style>

<style scoped>
.approver {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
</style>
