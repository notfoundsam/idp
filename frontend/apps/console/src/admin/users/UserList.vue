<script setup lang="ts">
import type { ListedUser, UserFilter } from '@idp/api-client'
import { Badge, Banner, Button, DataList, Field, Section, useI18n, type DataColumn } from '@idp/ui'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { hasStatus, roleOf, ROLES, statusBadgeOf, STATUSES, statusOf, useGroups, useServiceProviders, useUsers } from '../admin'
import GiveAccess from './GiveAccess.vue'

/** Every user of the tenant, the newest first. What narrows the list is in the address of the page, so going back from a card keeps it. */
const { t } = useI18n(CONSOLE_TEXTS)
const route = useRoute()
const router = useRouter()
const groups = useGroups()
const services = useServiceProviders()

const text = (value: unknown) => (typeof value === 'string' && value !== '' ? value : undefined)
const filter = computed<UserFilter>(() => ({
  role: ROLES.find((it) => it === route.query.role),
  status: STATUSES.find((it) => it === route.query.status),
  groupId: text(route.query.group),
  serviceProviderId: text(route.query.service),
}))
const narrowed = computed(() => Object.values(filter.value).some((it) => it !== undefined))

const narrowBy = (name: 'role' | 'status' | 'group' | 'service') =>
  computed({
    get: () => text(route.query[name]) ?? '',
    set: (value) => void router.replace({ query: { ...route.query, [name]: value === '' ? undefined : value } }),
  })
const role = narrowBy('role')
const status = narrowBy('status')
const group = narrowBy('group')
const service = narrowBy('service')

const list = useUsers(filter)
const users = computed(() => list.data.value?.pages.flatMap((page) => page.users) ?? [])

/** Only users the list shows can be selected, so nobody gets access unseen. */
const selected = ref<string[]>([])
watch(filter, () => {
  selected.value = []
})
const everybody = computed({
  get: () => users.value.length > 0 && selected.value.length === users.value.length,
  set: (all) => {
    selected.value = all ? users.value.map((it) => it.id) : []
  },
})

const columns = computed<DataColumn<ListedUser>[]>(() => [
  { key: 'selected', label: t('users.select') },
  { key: 'email', label: t('users.searchEmail') },
  { key: 'name', label: t('user.name'), value: (it) => it.name ?? t('user.noName') },
  { key: 'role', label: t('user.role'), value: (it) => roleOf(t, it.role) },
  { key: 'status', label: t('user.status') },
])
</script>

<template>
  <Section :title="t('users.listTitle')" :description="t('users.listDescription')">
    <div class="user-filter" role="group" :aria-label="t('users.filter')">
      <Field id="filter-role" :label="t('user.role')">
        <template #default="{ control }">
          <select v-bind="control" v-model="role">
            <option value="">{{ t('users.any') }}</option>
            <option v-for="option in ROLES" :key="option" :value="option">{{ roleOf(t, option) }}</option>
          </select>
        </template>
      </Field>
      <Field id="filter-status" :label="t('user.status')">
        <template #default="{ control }">
          <select v-bind="control" v-model="status">
            <option value="">{{ t('users.any') }}</option>
            <option v-for="option in STATUSES" :key="option" :value="option">{{ statusOf(t, option) }}</option>
          </select>
        </template>
      </Field>
      <Field v-if="(groups.data.value ?? []).length > 0" id="filter-group" :label="t('users.filterGroup')">
        <template #default="{ control }">
          <select v-bind="control" v-model="group">
            <option value="">{{ t('users.any') }}</option>
            <option v-for="option in groups.data.value" :key="option.id" :value="option.id">{{ option.name }}</option>
          </select>
        </template>
      </Field>
      <Field v-if="(services.data.value ?? []).length > 0" id="filter-service" :label="t('users.filterService')">
        <template #default="{ control }">
          <select v-bind="control" v-model="service">
            <option value="">{{ t('users.any') }}</option>
            <option v-for="option in services.data.value" :key="option.id" :value="option.id">{{ option.name }}</option>
          </select>
        </template>
      </Field>
    </div>

    <Banner v-if="narrowed && (hasStatus(list.error.value, 404) || hasStatus(list.error.value, 400))" variant="warning" data-testid="filter-gone">
      {{ t('users.filterGone') }}
      <template #actions>
        <RouterLink :to="{ name: 'users' }">{{ t('users.showAll') }}</RouterLink>
      </template>
    </Banner>
    <ProblemMessage v-else :error="list.error.value" />
    <p v-if="list.isPending.value && !list.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>

    <template v-if="list.data.value && !list.error.value">
      <GiveAccess :selected="selected" @given="selected = []" />
      <label v-if="users.length > 0" class="user-all">
        <input v-model="everybody" type="checkbox" name="select-all" />
        {{ t('users.selectAll') }}
      </label>
      <DataList
        :label="t('users.listTitle')"
        :columns="columns"
        :rows="users"
        :row-key="(it) => it.id"
        row-test-id="listed-user"
        :row-status="(it) => it.status"
        :empty-title="t('users.nobodyMatches')"
        empty-test-id="no-listed-users"
      >
        <template #cell-selected="{ row }">
          <input v-model="selected" class="user-select" type="checkbox" name="select" :value="row.id" :aria-label="t('users.selectNamed', { email: row.email })" />
        </template>
        <template #cell-email="{ row }">
          <RouterLink class="user-link" :to="{ name: 'user', params: { id: row.id } }">{{ row.email }}</RouterLink>
        </template>
        <template #cell-status="{ row }">
          <Badge :variant="statusBadgeOf(row.status)">{{ statusOf(t, row.status) }}</Badge>
        </template>
      </DataList>
      <div v-if="list.hasNextPage.value" class="console-actions">
        <Button :loading="list.isFetchingNextPage.value" @click="list.fetchNextPage()">{{ t('users.more') }}</Button>
      </div>
    </template>
  </Section>
</template>

<style scoped>
.user-filter {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 11rem), 1fr));
  gap: var(--space-3) var(--space-4);
  margin-bottom: var(--space-4);
}

.user-all {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--target-min);
}

.user-select {
  min-width: var(--space-6);
  min-height: var(--space-6);
}

.user-link {
  overflow-wrap: anywhere;
}
</style>
