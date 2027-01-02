<script setup lang="ts">
import type { AuditEntry } from '@idp/api-client'
import { Banner, Button, DataList, Field, FilterBar, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { useMutation } from '@tanstack/vue-query'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { aboutOf, actionOf, hasStatus, JOURNAL_KINDS, referenceOf, targetOf, targetTypeOf, TYPED_LOGIN, useJournal, type JournalFilter } from '../admin'
import EventDetails from './EventDetails.vue'
import EventTarget from './EventTarget.vue'
import EventActor from './EventActor.vue'

/** What narrows the log is in the address of the page, so a link leads to it. A login of a user never is: its search gives the ID. */
const { admin } = useConsole()
const { t, d } = useI18n(CONSOLE_TEXTS)
const route = useRoute()
const router = useRouter()

const text = (value: unknown) => (typeof value === 'string' && value !== '' ? value : undefined)
const filter = computed<JournalFilter>(() => ({
  target: targetOf(route.query.targetType, route.query.targetId),
  person: text(route.query.person),
  kind: JOURNAL_KINDS.find((it) => it === route.query.kind),
  from: text(route.query.from),
  until: text(route.query.until),
  reference: referenceOf(route.query.reference),
}))
const active = computed(() => Object.values(filter.value).filter((it) => it !== undefined).length)

const journal = useJournal(filter)
const entries = computed(() => journal.data.value?.pages.flatMap((page) => page.entries) ?? [])
const names = computed(() => new Map(journal.data.value?.pages.flatMap((page) => Object.entries(page.names)) ?? []))

const kind = ref('')
const from = ref('')
const until = ref('')
const login = ref('')
const reference = ref('')
const malformed = ref(false)
watch(
  filter,
  (current) => {
    kind.value = current.kind ?? ''
    from.value = current.from ?? ''
    until.value = current.until ?? ''
    reference.value = current.reference ?? ''
    malformed.value = false
    if (current.person === undefined) login.value = ''
  },
  { immediate: true },
)

const search = useMutation({ mutationFn: (wanted: string) => admin.searchUsers(wanted) })
const missing = ref<string | null>(null)

async function narrow() {
  missing.value = null
  const shown = referenceOf(reference.value)
  malformed.value = shown === undefined && reference.value.trim() !== ''
  if (malformed.value) return
  const wanted = login.value.trim()
  let person = filter.value.person
  if (wanted !== '') {
    const [found] = await search.mutateAsync(wanted).catch(() => [undefined])
    if (search.isError.value) return
    if (found === undefined) {
      missing.value = wanted
      return
    }
    person = found.id
  }
  const { targetType, targetId } = route.query
  await router.push({
    name: 'audit',
    query: { targetType, targetId, person, kind: text(kind.value), from: text(from.value), until: text(until.value), reference: shown },
  })
}

async function reset() {
  missing.value = null
  search.reset()
  login.value = ''
  reference.value = ''
  malformed.value = false
  await router.push({ name: 'audit' })
}

const columns = computed<DataColumn<AuditEntry>[]>(() => [
  { key: 'time', label: t('journal.time'), nowrap: true, value: (it) => d(it.occurredAt) },
  { key: 'action', label: t('journal.action') },
  { key: 'actor', label: t('journal.by') },
  { key: 'target', label: t('journal.target') },
])
</script>

<template>
  <PageHeader :title="t('nav.audit')" :description="t('journal.description')" />
  <Section>
    <FilterBar :label="t('journal.filters')" :active="active" data-testid="journal-filters" @submit="narrow">
      <Field id="journal-kind" :label="t('journal.kind')">
        <template #default="{ control }">
          <select v-bind="control" v-model="kind" name="kind">
            <option value="">{{ t('journal.anyKind') }}</option>
            <option v-for="option in JOURNAL_KINDS" :key="option" :value="option">{{ t(`journalKind.${option}` as const) }}</option>
          </select>
        </template>
      </Field>
      <Field id="journal-from" v-model="from" :label="t('journal.from')" name="from" type="date" :max="until || undefined" />
      <Field id="journal-until" v-model="until" :label="t('journal.until')" name="until" type="date" :min="from || undefined" />
      <Field id="journal-person" v-model="login" v-bind="TYPED_LOGIN" :label="t('users.login')" name="person" />
      <Field
        id="journal-reference"
        v-model="reference"
        :label="t('journal.reference')"
        placeholder="K7QM-3XRD"
        :error="malformed ? t('journal.noReference') : undefined"
        name="reference"
        autocomplete="off"
        autocapitalize="characters"
        spellcheck="false"
      />
      <template #actions>
        <Button type="submit" :loading="search.isPending.value">{{ t('journal.show') }}</Button>
        <Button v-if="active > 0" @click="reset">{{ t('journal.reset') }}</Button>
      </template>
    </FilterBar>
    <ProblemMessage :error="search.error.value" />
    <Banner v-if="missing" data-testid="no-person">{{ t('users.noUser', { login: missing }) }}</Banner>

    <Banner v-if="filter.person" data-testid="audit-filter">
      {{ t('journal.onlyPerson') }} <span class="journal-id">{{ names.get(filter.person) ?? filter.person }}</span>
      <template #actions>
        <RouterLink :to="{ name: 'audit' }">{{ t('journal.showAll') }}</RouterLink>
      </template>
    </Banner>
    <Banner v-else-if="filter.target" data-testid="audit-filter">
      {{ t('journal.only') }} {{ targetTypeOf(t, filter.target.type) }}
      <span class="journal-id">{{ names.get(filter.target.id) ?? filter.target.id }}</span>
      <template #actions>
        <RouterLink :to="{ name: 'audit' }">{{ t('journal.showAll') }}</RouterLink>
      </template>
    </Banner>

    <Banner v-if="hasStatus(journal.error.value, 400)" variant="danger" data-testid="audit-refused">{{ t('journal.refused') }}</Banner>
    <ProblemMessage v-else :error="journal.error.value" />
    <p v-if="journal.isPending.value && !journal.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>

    <template v-if="journal.data.value">
      <DataList
        :label="t('journal.records')"
        :columns="columns"
        :rows="entries"
        :row-key="(it) => it.id"
        row-test-id="audit-entry"
        :empty-title="filter.reference ? t('journal.unknownReference', { reference: filter.reference }) : t('journal.empty')"
        empty-test-id="no-audit-entries"
      >
        <template #cell-action="{ row }">
          <EventDetails :entry="row" :names="names">{{ actionOf(t, row.action, aboutOf(row, names)) }}</EventDetails>
        </template>
        <template #cell-actor="{ row }"><EventActor :entry="row" /></template>
        <template #cell-target="{ row }"><EventTarget :entry="row" :names="names" /></template>
      </DataList>
      <div v-if="journal.hasNextPage.value" class="console-actions">
        <Button :loading="journal.isFetchingNextPage.value" @click="journal.fetchNextPage()">{{ t('journal.older') }}</Button>
      </div>
      <p v-else-if="entries.length > 0" class="console-muted" data-testid="audit-end">{{ t('journal.end') }}</p>
    </template>
  </Section>
</template>

<style scoped>
.journal-id {
  overflow-wrap: anywhere;
}
</style>
