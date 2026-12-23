<script setup lang="ts">
import type { OpsOperator, OpsOperatorChange } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DataList, Dialog, Field, PageHeader, Section, type DataColumn } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { problemOf } from '../api'
import { useOps } from '../context'
import { approvalsOf, changeKindOf, pendingFirst, statusVariant, timeOf, whoOf } from '../format'

const { ops, session } = useOps()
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
  { key: 'via', label: 'Added by', value: (it) => ADDED_VIA.get(it.addedVia) ?? it.addedVia },
  { key: 'invited', label: 'Invited until', value: (it) => (it.status === 'INVITED' ? timeOf(it.invitedUntil) : '—') },
  { key: 'created', label: 'Since', value: (it) => timeOf(it.createdAt) },
]

const subjectOf = (change: OpsOperatorChange) => change.operatorName ?? change.displayName ?? change.operatorId ?? '—'

const changeColumns: DataColumn<OpsOperatorChange>[] = [
  { key: 'status', label: 'Status' },
  { key: 'kind', label: 'Kind', value: (it) => changeKindOf(it.kind) },
  { key: 'subject', label: 'Operator' },
  { key: 'author', label: 'Author', value: (it) => whoOf(it.author, it.authorName) },
  { key: 'approvals', label: 'Approvals', value: approvalsOf },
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

/** The operator a re-enrolment or removal is about, chosen from the menu of its row and confirmed in a dialog. */
const target = ref<{ kind: 'REENROL' | 'REMOVE'; operator: OpsOperator } | null>(null)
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

const actionsOf = (operator: OpsOperator) =>
  operator.status === 'REMOVED'
    ? []
    : [
        { label: 'Re-enrol', select: () => (target.value = { kind: 'REENROL', operator }) },
        { label: 'Remove', danger: true, select: () => (target.value = { kind: 'REMOVE', operator }) },
      ]

onMounted(load)
</script>

<template>
  <PageHeader title="Operators" description="Who is an operator changes only by an operator change, which other operators approve.">
    <template #actions>
      <Dialog v-model:open="adding" title="Add an operator" description="The enrolment link goes to this address after the last approval.">
        <template #trigger>
          <Button variant="primary" data-testid="add-operator">Add an operator</Button>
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
      </DataList>
    </Section>
    <Section title="Operator changes" description="The newest 100, waiting ones first.">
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
          <RouterLink :to="{ name: 'operator-change', params: { id: row.id } }" data-testid="change-link">{{ subjectOf(row) }}</RouterLink>
        </template>
      </DataList>
    </Section>
  </template>
  <ConfirmDialog
    v-model:open="confirming"
    :title="target?.kind === 'REMOVE' ? `Ask to remove ${target.operator.displayName}?` : `Ask to re-enrol ${target?.operator.displayName ?? ''}?`"
    confirm-label="Submit for approval"
    :action="submitTarget"
    :danger="target?.kind === 'REMOVE'"
  >
    <template v-if="target?.kind === 'REMOVE'">
      After the last approval the operator can no longer log in: their passkeys go and their sessions end.
    </template>
    <template v-else>
      After the last approval the passkeys of the operator go, their sessions end, and a new enrolment link goes to
      {{ target?.operator.email }}.
    </template>
    <template #error="{ error }"><p role="alert">{{ problemOf(error, 'submit') }}</p></template>
  </ConfirmDialog>
</template>

<style scoped src="./page.css"></style>
