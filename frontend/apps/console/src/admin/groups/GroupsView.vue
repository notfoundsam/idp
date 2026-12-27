<script setup lang="ts">
import { lacksFeature, type GroupSummary } from '@idp/api-client'
import { Badge, Banner, Button, DataList, Dialog, Field, PageHeader, Section, useI18n, type DataColumn } from '@idp/ui'
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import { GROUPS, hasStatus, useGroups } from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import { noticeText, useAdminStore } from '../store'

const { admin } = useConsole()
const { t, n } = useI18n(CONSOLE_TEXTS)
const router = useRouter()
const store = useAdminStore()
const entitlements = useEntitlements()
const creates = useFeature('GROUPS')
const notice = ref(store.take())
const groups = useGroups()

const creating = ref(false)
const name = ref('')
const description = ref('')
const create = useChange(
  () => admin.createGroup({ name: name.value, description: description.value }),
  [GROUPS],
  async (id) => {
    store.notice = { key: 'notice.groupCreated', name: name.value.trim() }
    await router.push({ name: 'group', params: { id } })
  },
)

function submit() {
  notice.value = null
  create.mutate(undefined)
}

/** A refusal for the plan opens its explanation, which takes the place of the form. */
watch(
  () => store.refusal,
  (refusal) => {
    if (refusal !== null) creating.value = false
  },
)
const refused = computed(() => (lacksFeature(create.error.value) ? create.error.value : null))

watch(creating, (open) => {
  if (!open) return
  create.reset()
  name.value = ''
  description.value = ''
})

const columns = computed<DataColumn<GroupSummary>[]>(() => [
  { key: 'name', label: t('groups.name') },
  { key: 'description', label: t('groups.descriptionField'), value: (it) => it.description ?? t('journal.none') },
  { key: 'members', label: t('groups.members'), value: (it) => n(it.members) },
])
</script>

<template>
  <PageHeader :title="t('nav.groups')" :description="t('groups.description')">
    <template v-if="entitlements.data.value" #actions>
      <HubAction v-if="!creates" :label="t('groups.create')" reason="GROUPS" variant="primary" />
      <Dialog v-else v-model:open="creating" :title="t('groups.create')" :description="t('groups.createDescription')">
        <template #trigger>
          <Button variant="primary">{{ t('groups.create') }}</Button>
        </template>
        <form class="console-form" data-testid="group-form" @submit.prevent="submit">
          <Field id="group-name" v-model="name" :label="t('groups.name')" name="group-name" maxlength="200" autocomplete="off" required />
          <Field id="group-description" v-model="description" :label="t('groups.descriptionField')" name="group-description" maxlength="500" autocomplete="off" />
          <Banner v-if="hasStatus(create.error.value, 409)" variant="danger">{{ t('refused.groupName') }}</Banner>
          <ProblemMessage v-else :error="create.error.value" :rejected="t('refused.group')" />
          <div class="console-actions">
            <Button type="submit" variant="primary" :loading="create.isPending.value">{{ t('groups.createSubmit') }}</Button>
          </div>
        </form>
      </Dialog>
    </template>
  </PageHeader>

  <div class="console-stack">
    <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>
    <ProblemMessage v-if="!creating" :error="refused" />

    <Section :title="t('groups.list')">
      <ProblemMessage :error="groups.error.value" />
      <p v-if="groups.isPending.value && !groups.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <DataList
        v-if="groups.data.value"
        :label="t('groups.list')"
        :columns="columns"
        :rows="groups.data.value"
        :row-key="(it) => it.id"
        :row-name="(it) => it.name"
        row-test-id="group-item"
        :empty-title="t('groups.none')"
        empty-test-id="no-groups"
      >
        <template #cell-name="{ row }">
          <span class="group-name">
            <RouterLink :to="{ name: 'group', params: { id: row.id } }">{{ row.name }}</RouterLink>
            <Badge v-if="row.managed" data-testid="managed-badge">{{ t('directory.badge') }}</Badge>
          </span>
        </template>
      </DataList>
    </Section>
  </div>
</template>

<style scoped>
.group-name {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
</style>
