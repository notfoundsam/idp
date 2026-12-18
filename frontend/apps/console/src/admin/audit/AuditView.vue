<script setup lang="ts">
import type { AuditEntry, AuditTargetType } from '@idp/api-client'
import { Banner, Button, DataList, EmptyState, Field, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useDates } from '../../format'
import { CONSOLE_TEXTS } from '../../i18n'
import { actorOf, hasStatus, journalOf, TARGET_TYPES, targetOf, targetTypeOf, useJournal } from '../admin'

const route = useRoute()
const dateOf = useDates()
const { t } = useI18n(CONSOLE_TEXTS)
const router = useRouter()
const target = computed(() => targetOf(route.query.targetType, route.query.targetId))
const journal = useJournal(target)
const entries = computed(() => journal.data.value?.pages.flatMap((page) => page.entries) ?? [])

const wantedType = ref<AuditTargetType>('USER')
const wantedId = ref('')

watch(
  target,
  (current) => {
    if (current === undefined) return
    wantedType.value = current.type
    wantedId.value = current.id
  },
  { immediate: true },
)

async function filter() {
  await router.push(journalOf({ type: wantedType.value, id: wantedId.value.trim() }))
}

const detailsOf = (entry: AuditEntry) => Object.entries(entry.details ?? {}).map(([key, value]) => `${key}: ${value}`)

const columns = computed<DataColumn<AuditEntry>[]>(() => [
  { key: 'time', label: t('journal.time'), value: (it) => dateOf(it.occurredAt) },
  { key: 'action', label: t('journal.action') },
  { key: 'actor', label: t('journal.by') },
  { key: 'target', label: t('journal.target') },
  { key: 'ip', label: t('journal.address') },
  { key: 'details', label: t('journal.details') },
])
</script>

<template>
  <PageHeader :title="t('nav.audit')" :description="t('journal.description')" />
  <div class="console-stack">
    <Section :title="t('journal.filter')">
      <form class="journal-filter" data-testid="target-form" @submit.prevent="filter">
        <Field id="target-type" :label="t('journal.target')">
          <template #default="{ control }">
            <select v-bind="control" v-model="wantedType" name="target-type">
              <option v-for="option in TARGET_TYPES" :key="option" :value="option">{{ targetTypeOf(t, option) }}</option>
            </select>
          </template>
        </Field>
        <Field id="target-id" v-model="wantedId" :label="t('journal.targetId')" name="target-id" type="text" autocomplete="off" required />
        <div class="console-actions">
          <Button type="submit">{{ t('journal.show') }}</Button>
        </div>
      </form>
    </Section>

    <Section :title="t('journal.records')">
      <div class="console-form">
        <Banner v-if="target" data-testid="audit-filter">
          {{ t('journal.only') }} {{ targetTypeOf(t, target.type) }} <code class="journal-id">{{ target.id }}</code>
          <template #actions>
            <RouterLink :to="{ name: 'audit' }">{{ t('journal.showAll') }}</RouterLink>
          </template>
        </Banner>

        <Banner v-if="hasStatus(journal.error.value, 400)" variant="danger" data-testid="audit-refused">{{ t('journal.refused') }}</Banner>
        <ProblemMessage v-else :error="journal.error.value" />
        <p v-if="journal.isPending.value && !journal.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>

        <template v-if="journal.data.value">
          <EmptyState v-if="entries.length === 0" :title="t('journal.empty')" data-testid="no-audit-entries" />
          <DataList
            v-else
            :label="t('journal.records')"
            :columns="columns"
            :rows="entries"
            :row-key="(it) => it.id"
            row-test-id="audit-entry"
            :empty-title="t('journal.empty')"
          >
            <template #cell-action="{ row }">
              <code data-testid="audit-action">{{ row.action }}</code>
            </template>
            <template #cell-actor="{ row }">
              <RouterLink v-if="row.actorType === 'USER' && row.actorId" :to="{ name: 'user', params: { id: row.actorId } }">
                {{ actorOf(t, row) }}
              </RouterLink>
              <template v-else>{{ actorOf(t, row) }}</template>
            </template>
            <template #cell-target="{ row }">
              <template v-if="row.targetType && row.targetId">
                {{ targetTypeOf(t, row.targetType) }}
                <RouterLink :to="journalOf({ type: row.targetType, id: row.targetId })" data-testid="audit-target">
                  <code class="journal-id">{{ row.targetId }}</code>
                </RouterLink>
              </template>
              <template v-else>{{ t('journal.none') }}</template>
            </template>
            <template #cell-ip="{ row }">
              <span v-if="row.details === null" data-testid="audit-erased">{{ t('journal.erased') }}</span>
              <span v-else data-testid="audit-ip">{{ row.ip ?? t('journal.none') }}</span>
            </template>
            <template #cell-details="{ row }">
              <template v-if="row.details === null">{{ t('journal.removed') }}</template>
              <div v-else data-testid="audit-details">
                <ul v-if="detailsOf(row).length > 0" class="journal-details">
                  <li v-for="detail in detailsOf(row)" :key="detail">{{ detail }}</li>
                </ul>
                <template v-else>{{ t('journal.none') }}</template>
              </div>
            </template>
          </DataList>
          <div v-if="journal.hasNextPage.value" class="console-actions">
            <Button :loading="journal.isFetchingNextPage.value" @click="journal.fetchNextPage()">{{ t('journal.older') }}</Button>
          </div>
          <p v-else-if="entries.length > 0" class="console-muted" data-testid="audit-end">{{ t('journal.end') }}</p>
        </template>
      </div>
    </Section>
  </div>
</template>

<style scoped>
.journal-filter {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.journal-id {
  font-size: var(--text-xs);
  overflow-wrap: anywhere;
}

.journal-details {
  padding: 0;
  list-style: none;
}

@media (min-width: 640px) {
  .journal-filter {
    flex-direction: row;
    flex-wrap: wrap;
    align-items: flex-end;
  }

  .journal-filter > :deep(.field) {
    flex: 1 1 12rem;
  }
}
</style>
