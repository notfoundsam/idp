<script setup lang="ts">
import { loginOf, type ListedUser, type UserFilter } from '@idp/api-client'
import { Badge, Banner, DataList, Field, FilterBar, ListPager, useI18n, type DataColumn } from '@idp/ui'
import { computed, nextTick, ref, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { hasStatus, roleOf, ROLES, statusBadgeOf, STATUSES, statusOf, useGroups, USERS_ON_PAGE, useServiceProvider, useServiceProviders, useUsers } from '../admin'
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
const active = computed(() => Object.values(filter.value).filter((it) => it !== undefined).length)

const narrowBy = (name: 'role' | 'status' | 'group' | 'service') =>
  computed({
    get: () => text(route.query[name]) ?? '',
    set: (value) => void router.replace({ query: { ...route.query, [name]: value === '' ? undefined : value, page: undefined } }),
  })
const role = narrowBy('role')
const status = narrowBy('status')
const group = narrowBy('group')
const service = narrowBy('service')
/** The page of a service marks only whom it lists, so the members of its groups get their mark here. */
const narrowedTo = useServiceProvider(service)
const needsEmail = computed(() => service.value !== '' && narrowedTo.data.value?.serviceProvider.settings.nameIdFormat === 'EMAIL')

const page = computed(() => {
  const wanted = Number(route.query.page ?? 1)
  return Number.isSafeInteger(wanted) && wanted > 0 ? wanted : 1
})
const list = useUsers(filter, page)
const users = computed(() => list.data.value?.users ?? [])
const total = computed(() => list.data.value?.total ?? 0)

const top = useTemplateRef<HTMLElement>('top')
const pageOf = (to: number) => ({ query: { ...route.query, page: to === 1 ? undefined : String(to) } })

/** The new page starts in sight, and a keyboard or a screen reader goes on from there. */
async function go(to: number) {
  await router.push(pageOf(to))
  await nextTick()
  top.value?.scrollIntoView()
  top.value?.focus({ preventScroll: true })
}

/** Users were erased, or a link is old: the last page there is shows instead of an empty one. */
watch([list.data, list.isPlaceholderData], ([read, stale]) => {
  if (read === undefined || stale || read.users.length > 0 || read.total === 0) return
  void router.replace(pageOf(Math.ceil(read.total / USERS_ON_PAGE)))
})

/** Only users the list shows can be selected, so nobody gets access unseen. */
const selected = ref<string[]>([])
watch([filter, page], () => {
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
  { key: 'login', label: t('users.login') },
  { key: 'name', label: t('user.name'), value: (it) => it.name ?? t('user.notGiven') },
  { key: 'role', label: t('user.role'), value: (it) => roleOf(t, it.role) },
  { key: 'status', label: t('user.status') },
])
</script>

<template>
  <div ref="top" class="user-list" tabindex="-1" role="group" :aria-label="t('users.listTitle')">
    <FilterBar :label="t('users.filter')" :active="active">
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
    </FilterBar>

    <Banner v-if="active > 0 && (hasStatus(list.error.value, 404) || hasStatus(list.error.value, 400))" variant="warning" data-testid="filter-gone">
      {{ t('users.filterGone') }}
      <template #actions>
        <RouterLink :to="{ name: 'users' }">{{ t('users.showAll') }}</RouterLink>
      </template>
    </Banner>
    <ProblemMessage v-else :error="list.error.value" />
    <p v-if="list.isPending.value && !list.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>

    <template v-if="list.data.value && !list.error.value">
      <div v-if="users.length > 0" class="user-tools">
        <label class="user-all">
          <input v-model="everybody" type="checkbox" name="select-all" />
          {{ t('users.selectAll') }}
        </label>
        <GiveAccess :selected="selected" @given="selected = []" />
      </div>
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
          <input v-model="selected" class="user-select" type="checkbox" name="select" :value="row.id" :aria-label="t('users.selectNamed', { login: loginOf(row) })" />
        </template>
        <template #cell-login="{ row }">
          <RouterLink class="user-link" :to="{ name: 'user', params: { id: row.id } }">{{ loginOf(row) }}</RouterLink>
        </template>
        <template #cell-status="{ row }">
          <span class="user-states">
            <Badge :variant="statusBadgeOf(row.status)">{{ statusOf(t, row.status) }}</Badge>
            <Badge v-if="needsEmail && row.email === null" variant="warning" data-testid="lacks-email">{{ t('service.lacksEmail') }}</Badge>
          </span>
        </template>
      </DataList>
      <ListPager :page="page" :size="USERS_ON_PAGE" :total="total" @go="go" />
    </template>
  </div>
</template>

<style scoped>
.user-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  scroll-margin-top: calc(var(--space-12) + var(--space-6));
}

.user-list:focus {
  outline: none;
}

.user-tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3) var(--space-6);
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

.user-states {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1) var(--space-2);
}

.user-link {
  overflow-wrap: anywhere;
}
</style>
