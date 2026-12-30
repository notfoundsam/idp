<script setup lang="ts">
import type { AuditEntry } from '@idp/api-client'
import { DataList, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { computed } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { aboutOf, actionOf, useOverview } from '../admin'
import EventActor from '../audit/EventActor.vue'
import EventTarget from '../audit/EventTarget.vue'
import AttentionList from './AttentionList.vue'
import FirstSteps from './FirstSteps.vue'
import OverviewNumbers from './OverviewNumbers.vue'

const { t, d } = useI18n(CONSOLE_TEXTS)
const overview = useOverview()
const names = computed(() => new Map(Object.entries(overview.data.value?.names ?? {})))

const columns = computed<DataColumn<AuditEntry>[]>(() => [
  { key: 'time', label: t('journal.time'), nowrap: true, value: (it) => d(it.occurredAt) },
  { key: 'action', label: t('journal.action'), value: (it) => actionOf(t, it.action, aboutOf(it, names.value)) },
  { key: 'actor', label: t('journal.by') },
  { key: 'target', label: t('journal.target') },
])
</script>

<template>
  <PageHeader :title="t('nav.overview')" :description="t('overview.description')" />
  <ProblemMessage :error="overview.error.value" />
  <p v-if="overview.isPending.value && !overview.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
  <div v-if="overview.data.value" class="console-stack">
    <FirstSteps :overview="overview.data.value" />
    <AttentionList :overview="overview.data.value" />
    <OverviewNumbers :overview="overview.data.value" />
    <Section :title="t('overview.changes')" :description="t('overview.changesDescription')">
      <DataList
        :label="t('overview.changes')"
        :columns="columns"
        :rows="overview.data.value.events"
        :row-key="(it) => it.id"
        row-test-id="overview-event"
        :empty-title="t('user.noEvents')"
      >
        <template #cell-actor="{ row }"><EventActor :entry="row" /></template>
        <template #cell-target="{ row }"><EventTarget :entry="row" :names="names" /></template>
      </DataList>
      <RouterLink :to="{ name: 'audit' }" data-testid="overview-journal">{{ t('overview.allChanges') }}</RouterLink>
    </Section>
  </div>
</template>
