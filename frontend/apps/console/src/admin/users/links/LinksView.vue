<script setup lang="ts">
import { LINKS_PER_CALL, type AccessLink, type ListedUser } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, DataList, ListPager, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { computed, nextTick, ref, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter, type RouteLocationNormalized } from 'vue-router'
import BackLink from '../../../components/BackLink.vue'
import ProblemMessage from '../../../components/ProblemMessage.vue'
import { useConsole } from '../../../context'
import { CONSOLE_TEXTS } from '../../../i18n'
import { useChange } from '../../../queries'
import { hasStatus, useLinkUsers, USERS } from '../../admin'
import { useLinkHold } from '../access-link'
import LinkWait from '../LinkWait.vue'
import { useListPage, useSelection } from '../list'
import AccessSheets from './AccessSheets.vue'

const { admin } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const route = useRoute()
const router = useRouter()

/** Whoever holds a link that works waits for none, but may have lost it. Then the admin picks who gets another. */
const holding = computed(() => route.query.again !== undefined)
const section = useTemplateRef<{ $el: HTMLElement }>('section')
const { page, go, goToLast } = useListPage(() => section.value?.$el)
/** Who waits comes from the top each time, since whoever got a link has left that list. */
const list = useLinkUsers(
  computed(() => (holding.value ? 'LIVE' : 'MISSING')),
  computed(() => (holding.value ? page.value : 1)),
  () => issue.isIdle.value || issue.isSuccess.value,
)
const users = computed(() => list.data.value?.users ?? [])
const total = computed(() => list.data.value?.total ?? 0)

const { selected, everybody } = useSelection(() => users.value)
const wanted = computed(() => (holding.value ? selected.value : users.value.map((it) => it.id)))
watch([holding, page], () => {
  selected.value = []
})
watch(holding, () => issue.reset())

/** The tokens stand here and on the sheets alone. */
const issued = ref<AccessLink[] | null>(null)
const leavingTo = ref<RouteLocationNormalized | null>(null)
const { held, pending, requesting } = useLinkHold(
  () => issued.value !== null,
  (to) => {
    if (issued.value !== null) leavingTo.value = to
  },
)

/**
 * Some set their password meanwhile, so the last page there is shows instead of an empty one. Not while sheets are on the screen or a
 * request runs, since the hold would take the move for the admin leaving.
 */
watch(
  () => [list.data.value, issued.value !== null || pending.value] as const,
  ([read, busy]) => {
    if (read !== undefined && !busy && holding.value && read.users.length === 0 && read.total > 0) void goToLast(read.total, LINKS_PER_CALL)
  },
  { immediate: true },
)

/** Answers nothing, because the cache of the changes would keep the tokens. */
const issue = useChange(async () => {
  const ids = wanted.value
  try {
    await requesting(async () => {
      const links = await admin.issueActivationLinks(ids)
      issued.value = links.sort((one, other) => ids.indexOf(one.userId) - ids.indexOf(other.userId))
    })
  } catch (error) {
    if (changedMeanwhile(error)) await list.refetch()
    throw error
  }
}, [USERS])
/** One user who may have no link any more refuses the links of all, and the list then lacks that user. */
const changedMeanwhile = (error: unknown) => hasStatus(error, 422) || hasStatus(error, 404)

const make = useTemplateRef<{ $el: HTMLElement }>('make')
const header = useTemplateRef<InstanceType<typeof PageHeader>>('header')

/** Why it failed stands beside the button, so the question closes either way. */
async function start() {
  await issue.mutateAsync(undefined).catch(() => undefined)
  await nextTick()
  if (issued.value === null) make.value?.$el.focus()
}

async function done() {
  issued.value = null
  selected.value = []
  await nextTick()
  header.value?.focus()
}

const asksToLeave = computed({
  get: () => leavingTo.value !== null,
  set: (open) => {
    if (!open) leavingTo.value = null
  },
})
async function leave() {
  const to = leavingTo.value
  issued.value = null
  await nextTick()
  if (to !== null) await router.push(to.fullPath)
}

const columns = computed<DataColumn<ListedUser>[]>(() => [
  ...(holding.value ? [{ key: 'selected', label: t('users.select') }] : []),
  { key: 'username', label: t('user.username') },
  { key: 'name', label: t('user.name'), value: (it) => it.name ?? t('user.notGiven') },
])
</script>

<template>
  <div :class="{ 'console-screen-only': issued }">
    <BackLink :to="{ name: 'users' }">{{ t('user.back') }}</BackLink>
    <PageHeader ref="header" :title="t('links.title')" :description="t('links.description')" />

    <Section
      v-if="!issued"
      ref="section"
      class="links-section"
      tabindex="-1"
      :title="holding ? t('links.holding') : t('links.waiting')"
      :description="holding ? t('links.holdingDescription') : t('links.waitingDescription')"
    >
      <ProblemMessage :error="list.error.value" />
      <p v-if="list.isPending.value && !list.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <Banner v-if="changedMeanwhile(issue.error.value)" variant="danger">{{ t('links.refused') }}</Banner>
      <ProblemMessage v-else :error="issue.error.value" />
      <LinkWait v-if="held && pending" data-testid="links-wait">{{ t('links.wait') }}</LinkWait>
      <template v-if="list.data.value && !list.error.value">
        <p v-if="!holding && total > users.length" data-testid="links-first">{{ t('links.first', { shown: users.length, all: total }) }}</p>
        <div v-if="users.length > 0" class="console-list-tools">
          <label v-if="holding" class="console-select-all">
            <input v-model="everybody" type="checkbox" name="select-all" />
            {{ t('users.selectAll') }}
          </label>
          <ConfirmDialog v-if="holding" :title="t('links.againTitle', { count: wanted.length })" :confirm-label="t('links.againConfirm')" :action="start">
            <template #trigger>
              <Button ref="make" variant="primary" :disabled="wanted.length === 0">{{ t('links.makeAgain') }}</Button>
            </template>
            <p>{{ t('links.againConsequence') }}</p>
          </ConfirmDialog>
          <Button v-else ref="make" variant="primary" :loading="issue.isPending.value" @click="start">{{ t('links.make', { count: users.length }) }}</Button>
        </div>
        <DataList
          :label="holding ? t('links.holding') : t('links.waiting')"
          :columns="columns"
          :rows="users"
          :row-key="(it) => it.id"
          row-test-id="link-user"
          :empty-title="holding ? t('links.nobodyHolds') : t('links.nobodyWaits')"
          empty-test-id="no-link-users"
        >
          <template #cell-selected="{ row }">
            <input v-model="selected" class="console-select" type="checkbox" name="select" :value="row.id" :aria-label="t('users.selectNamed', { login: row.username ?? '' })" />
          </template>
          <template #cell-username="{ row }">
            <RouterLink class="links-user" :to="{ name: 'user', params: { id: row.id } }">{{ row.username }}</RouterLink>
          </template>
        </DataList>
        <ListPager v-if="holding" :page="page" :size="LINKS_PER_CALL" :total="total" @go="go" />
      </template>
      <p>
        <RouterLink v-if="holding" :to="{ name: 'links' }">{{ t('links.toWaiting') }}</RouterLink>
        <RouterLink v-else :to="{ name: 'links', query: { again: null } }">{{ t('links.toHolding') }}</RouterLink>
      </p>
    </Section>
  </div>

  <AccessSheets v-if="issued" :links="issued" @done="done" />

  <ConfirmDialog v-model:open="asksToLeave" :title="t('links.leaveTitle')" :confirm-label="t('links.leaveConfirm')" :action="leave" danger>
    <p>{{ t('links.leaveConsequence') }}</p>
  </ConfirmDialog>
</template>

<style scoped>
/* It takes the focus only when a new page of the list starts there. */
.links-section {
  scroll-margin-top: calc(var(--app-bar-height) + var(--space-4));
}

.links-section:focus {
  box-shadow: var(--shadow-sm);
}

.links-user {
  overflow-wrap: anywhere;
}
</style>
