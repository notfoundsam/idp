<script setup lang="ts">
import { LINKS_PER_CALL, type AccessLink, type ListedUser } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, DataList, ListPager, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { computed, nextTick, onBeforeUnmount, ref, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter, type RouteLocationNormalized } from 'vue-router'
import BackLink from '../../../components/BackLink.vue'
import ProblemMessage from '../../../components/ProblemMessage.vue'
import { useConsole } from '../../../context'
import { CONSOLE_TEXTS } from '../../../i18n'
import { useChange } from '../../../queries'
import { hasStatus, useLinkUsers, USERS } from '../../admin'
import { useLinkHold } from '../access-link'
import AccessSheet from './AccessSheet.vue'

/** Sheets drawn before the browser gets a turn, so a hundred QR codes do not freeze a phone. */
const DRAWN_AT_ONCE = 2

const { admin, browser } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const route = useRoute()
const router = useRouter()

/** Whoever holds a link that works waits for none, but may have lost it. Then the admin picks who gets another. */
const holding = computed(() => route.query.again !== undefined)
const page = ref(1)
/** Who waits comes from the top each time, since whoever got a link has left that list. */
const list = useLinkUsers(holding, computed(() => (holding.value ? page.value : 1)), () => issue.isIdle.value || issue.isSuccess.value)
const users = computed(() => list.data.value?.users ?? [])
const total = computed(() => list.data.value?.total ?? 0)

const selected = ref<string[]>([])
const wanted = computed(() => (holding.value ? users.value.filter((it) => selected.value.includes(it.id)) : users.value))
const everybody = computed({
  get: () => users.value.length > 0 && wanted.value.length === users.value.length,
  set: (all) => {
    selected.value = all ? users.value.map((it) => it.id) : []
  },
})
watch(page, () => {
  selected.value = []
})
watch(holding, () => {
  page.value = 1
  selected.value = []
  issue.reset()
})
/** Some set their password meanwhile, so the last page there is shows instead of an empty one. */
watch(list.data, (read) => {
  if (read !== undefined && read.users.length === 0 && read.total > 0) page.value = Math.ceil(read.total / LINKS_PER_CALL)
})

/** The tokens stand here and on the sheets alone. */
const issued = ref<AccessLink[] | null>(null)
const drawn = ref(0)
/** A browser tells that it prints, and never whether anything came out. So the page keeps the sheets until the admin has looked. */
const printed = ref(false)
const waits = ref(false)
const leavingTo = ref<RouteLocationNormalized | null>(null)

const wait = useTemplateRef<{ $el: HTMLElement }>('wait')
const { pending, requesting } = useLinkHold(
  () => issued.value !== null,
  async (to) => {
    if (issued.value !== null) {
      leavingTo.value = to
      return
    }
    waits.value = true
    await nextTick()
    wait.value?.$el.scrollIntoView({ block: 'nearest' })
  },
)

/** Answers nothing, because the cache of the changes would keep the tokens. */
const issue = useChange(async () => {
  const ids = wanted.value.map((it) => it.id)
  waits.value = false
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
const sheets = useTemplateRef<HTMLElement>('sheets')
const header = useTemplateRef<InstanceType<typeof PageHeader>>('header')

/** Why it failed stands beside the button, so the question closes either way. */
async function start() {
  await issue.mutateAsync(undefined).catch(() => undefined)
  await nextTick()
  if (issued.value === null) make.value?.$el.focus()
}

watch(issued, async (links) => {
  drawn.value = 0
  printed.value = false
  if (links === null) return
  await nextTick()
  sheets.value?.focus()
  while (issued.value === links && drawn.value < links.length) {
    drawn.value += DRAWN_AT_ONCE
    await new Promise((resolve) => setTimeout(resolve))
  }
})
const ready = computed(() => issued.value !== null && drawn.value >= issued.value.length)

const prints = () => {
  printed.value = true
}
watch(ready, (now, _, onCleanup) => {
  if (!now) return
  window.addEventListener('beforeprint', prints)
  onCleanup(() => window.removeEventListener('beforeprint', prints))
})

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

onBeforeUnmount(() => {
  issued.value = null
})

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

    <div v-if="issued" ref="sheets" class="links-ready" tabindex="-1" role="group" :aria-label="t('links.ready', { count: issued.length })">
      <Section :title="t('links.ready', { count: issued.length })" :description="t('links.once')">
        <p v-if="!ready" class="console-muted" data-testid="links-drawing">{{ t('links.drawing', { done: drawn, all: issued.length }) }}</p>
        <Banner v-if="printed" data-testid="links-check">{{ t('links.check') }}</Banner>
        <p v-else class="console-muted">{{ t('links.cut') }}</p>
        <div class="console-actions">
          <Button v-if="printed" variant="primary" @click="done">{{ t('links.done') }}</Button>
          <Button :variant="printed ? 'secondary' : 'primary'" :loading="!ready" @click="browser.print()">
            {{ printed ? t('links.printAgain') : t('links.print') }}
          </Button>
        </div>
      </Section>
    </div>

    <Section v-else :title="holding ? t('links.holding') : t('links.waiting')" :description="holding ? t('links.holdingDescription') : t('links.waitingDescription')">
      <ProblemMessage :error="list.error.value" />
      <p v-if="list.isPending.value && !list.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <Banner v-if="changedMeanwhile(issue.error.value)" variant="danger">{{ t('links.refused') }}</Banner>
      <ProblemMessage v-else :error="issue.error.value" />
      <Banner v-if="waits && pending" ref="wait" data-testid="links-wait">{{ t('links.wait') }}</Banner>
      <template v-if="list.data.value && !list.error.value">
        <p v-if="!holding && total > users.length" data-testid="links-first">{{ t('links.first', { shown: users.length, all: total }) }}</p>
        <div v-if="users.length > 0" class="links-tools">
          <label v-if="holding" class="links-all">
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
            <input v-model="selected" class="links-select" type="checkbox" name="select" :value="row.id" :aria-label="t('users.selectNamed', { login: row.username ?? '' })" />
          </template>
          <template #cell-username="{ row }">
            <RouterLink class="links-user" :to="{ name: 'user', params: { id: row.id } }">{{ row.username }}</RouterLink>
          </template>
        </DataList>
        <ListPager v-if="holding" :page="page" :size="LINKS_PER_CALL" :total="total" @go="(to) => (page = to)" />
      </template>
      <p>
        <RouterLink v-if="holding" :to="{ name: 'links' }">{{ t('links.toWaiting') }}</RouterLink>
        <RouterLink v-else :to="{ name: 'links', query: { again: null } }">{{ t('links.toHolding') }}</RouterLink>
      </p>
    </Section>
  </div>

  <ul v-if="issued" class="links-sheets" :aria-label="t('links.sheets')">
    <AccessSheet v-for="link in issued.slice(0, drawn)" :key="link.userId" :link="link" />
  </ul>

  <ConfirmDialog v-model:open="asksToLeave" :title="t('links.leaveTitle')" :confirm-label="t('links.leaveConfirm')" :action="leave" danger>
    <p>{{ t('links.leaveConsequence') }}</p>
  </ConfirmDialog>
</template>

<style scoped>
.links-ready:focus {
  outline: none;
  box-shadow: none;
}

.links-tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3) var(--space-6);
}

.links-all {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--target-min);
}

.links-select {
  min-width: var(--space-6);
  min-height: var(--space-6);
}

.links-user {
  overflow-wrap: anywhere;
}

.links-sheets {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  padding: 0;
  list-style: none;
}

@media print {
  .links-sheets {
    display: block;
  }
}
</style>
