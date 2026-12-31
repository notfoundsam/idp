<script setup lang="ts">
import type { OpsApproval, OpsOperatorChangeStatus, OpsRequestStatus } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, Dialog, Field } from '@idp/ui'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { type Action, problemOf } from '../api'
import { useOps } from '../context'
import { timeInZoneOf } from '../format'

/**
 * Approve, reject and cancel of a waiting tenant request or operator change, and the veto of a scheduled one. Only what the operator
 * of the session may do shows: the author cancels and never approves or rejects, nor does the target of an operator change, only an
 * approver approves, nobody approves twice, and anyone but the target vetoes. Submitting and approving wait for the working hours;
 * rejecting, cancelling and vetoing do not.
 */
const props = defineProps<{
  noun: 'request' | 'change'
  item: {
    status: OpsRequestStatus | OpsOperatorChangeStatus
    author: string
    approvals: readonly OpsApproval[]
    requiredApprovals: number
    effectiveAt: string | null
  }
  /** The operator an operator change is about, who decides nothing of it. */
  target?: string | null
  /** Whether the last approval schedules the item for later instead of applying it at once. */
  delayed: boolean
  approve: () => Promise<unknown>
  reject: (reason: string) => Promise<unknown>
  cancel: () => Promise<unknown>
  veto: (reason: string) => Promise<unknown>
}>()
const emit = defineEmits<{ decided: [] }>()

const { ops, session, open } = useOps()
const me = computed(() => session.value.id)
const zone = computed(() => session.value.workingHours.zone)
const own = computed(() => props.item.author === me.value)
const about = computed(() => props.target !== undefined && props.target !== null && props.target === me.value)
const approved = computed(() => props.item.approvals.some((it) => it.operator === me.value))
const left = computed(() => Math.max(props.item.requiredApprovals - props.item.approvals.length, 0))

/**
 * Unknown until the operators are read. A list that does not load shows Approve as to an approver, and `ops` refuses the approval of
 * anyone else.
 */
const approver = ref<boolean | null>(null)

onMounted(async () => {
  try {
    approver.value = (await ops.client.listOperators()).operators.some((it) => it.id === me.value && it.approver)
  } catch {
    approver.value = true
  }
})

function withReason(send: (reason: string) => Promise<unknown>, action: Action) {
  const dialog = reactive({
    open: false,
    reason: '',
    busy: false,
    problem: null as string | null,
    async submit() {
      dialog.busy = true
      dialog.problem = null
      try {
        await send(dialog.reason.trim())
        dialog.open = false
        emit('decided')
      } catch (error) {
        dialog.problem = problemOf(error, action)
      } finally {
        dialog.busy = false
      }
    },
  })
  watch(
    () => dialog.open,
    (opened) => {
      if (!opened) return
      dialog.reason = ''
      dialog.problem = null
    },
  )
  return dialog
}

const rejection = withReason((reason) => props.reject(reason), 'decide')
const vetoing = withReason((reason) => props.veto(reason), props.noun === 'change' ? 'veto-change' : 'veto-request')

async function decide(action: () => Promise<unknown>) {
  await action()
  emit('decided')
}
</script>

<template>
  <div v-if="item.status === 'PENDING'" class="decision" data-testid="decision">
    <p class="decision__note" data-testid="needed-note">
      It needs {{ item.requiredApprovals }} approval{{ item.requiredApprovals === 1 ? '' : 's' }} now.
    </p>
    <template v-if="own">
      <p class="decision__note" data-testid="own-note">You submitted this {{ noun }}, so other operators approve or reject it.</p>
      <ConfirmDialog :title="`Withdraw this ${noun}?`" confirm-label="Withdraw" :action="() => decide(cancel)" danger>
        <template #trigger>
          <Button variant="secondary" data-testid="cancel">Withdraw</Button>
        </template>
        Nothing of it applies, and it cannot be submitted again from here.
        <template #error="{ error }">
          <Banner variant="danger">{{ problemOf(error, 'decide') }}</Banner>
        </template>
      </ConfirmDialog>
    </template>
    <p v-else-if="about" class="decision__note" data-testid="target-note">This change is about you, so other operators decide it.</p>
    <template v-else>
      <p v-if="approved" class="decision__note" data-testid="approved-note">
        You approved this {{ noun }}. It waits for {{ left }} more approval{{ left === 1 ? '' : 's' }}.
      </p>
      <p v-else-if="approver === false" class="decision__note" data-testid="not-approver-note">
        Only approvers approve. You may still reject this {{ noun }}.
      </p>
      <template v-else-if="approver">
        <p v-if="!open" class="decision__note" data-testid="approve-closed">Approving waits for the working hours.</p>
        <ConfirmDialog :title="`Approve this ${noun}?`" confirm-label="Approve" :action="() => decide(approve)">
          <template #trigger>
            <Button variant="primary" :disabled="!open" data-testid="approve">Approve</Button>
          </template>
          An approval cannot be taken back.
          <template v-if="delayed">
            The approval that reaches the number ops asks for schedules the {{ noun }}: it takes effect after a delay, and until then
            any operator but its target may veto it.
          </template>
          <template v-else>The approval that reaches the number ops asks for applies the {{ noun }} at once.</template>
          <template #error="{ error }">
            <Banner variant="danger">{{ problemOf(error, 'decide') }}</Banner>
          </template>
        </ConfirmDialog>
      </template>
      <Dialog v-model:open="rejection.open" :title="`Reject this ${noun}`">
        <template #trigger>
          <Button variant="danger" data-testid="reject">Reject</Button>
        </template>
        <form id="reject-form" class="decision__form" @submit.prevent="rejection.submit">
          <Banner v-if="rejection.problem" variant="danger" data-testid="reject-problem">{{ rejection.problem }}</Banner>
          <Field id="reason" v-model="rejection.reason" label="Reason" :hint="`Stays with the ${noun}, never in the journal`" maxlength="500" required autocomplete="off" />
        </form>
        <template #actions>
          <Button
            type="submit"
            form="reject-form"
            variant="danger"
            :loading="rejection.busy"
            :disabled="rejection.reason.trim() === ''"
            data-testid="confirm-reject"
          >
            Reject
          </Button>
        </template>
      </Dialog>
    </template>
  </div>
  <div v-else-if="item.status === 'SCHEDULED'" class="decision" data-testid="schedule">
    <p class="decision__note" data-testid="scheduled-note">
      Takes effect at <strong data-testid="effective-at">{{ timeInZoneOf(item.effectiveAt, zone) }}</strong>. Until then any
      operator but its target may veto it, at any hour.
    </p>
    <p v-if="about" class="decision__note" data-testid="target-note">This change is about you, so other operators may veto it.</p>
    <Dialog v-else v-model:open="vetoing.open" :title="`Veto this ${noun}`">
      <template #trigger>
        <Button variant="danger" data-testid="veto">Veto</Button>
      </template>
      <form id="veto-form" class="decision__form" @submit.prevent="vetoing.submit">
        <p>A veto is final: nothing of it applies, and its author submits it again if it is still wanted.</p>
        <Banner v-if="vetoing.problem" variant="danger" data-testid="veto-problem">{{ vetoing.problem }}</Banner>
        <Field id="veto-reason" v-model="vetoing.reason" label="Reason" :hint="`Stays with the ${noun}, never in the journal`" maxlength="500" required autocomplete="off" />
      </form>
      <template #actions>
        <Button type="submit" form="veto-form" variant="danger" :loading="vetoing.busy" :disabled="vetoing.reason.trim() === ''" data-testid="confirm-veto">
          Veto
        </Button>
      </template>
    </Dialog>
  </div>
</template>

<style scoped>
.decision {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
}

.decision__note {
  flex-basis: 100%;
  color: var(--color-text-muted);
}

.decision__form {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}
</style>
