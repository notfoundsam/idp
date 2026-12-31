<script setup lang="ts">
import { PRECONDITION_FAILED, type VersionedGroup } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, Field, PageHeader, Section, useI18n } from '@idp/ui'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, reactive, ref, toRef } from 'vue'
import { useRouter } from 'vue-router'
import BackLink from '../../components/BackLink.vue'
import DangerRow from '../../components/DangerRow.vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import {
  GROUPS,
  hasStatus,
  journalOf,
  SERVICE_PROVIDERS,
  useGroup,
  useGroupMembers,
  USERS,
  useServiceProviders,
  useVersionedForm,
} from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import { noticeText, useAdminStore, type AdminNotice } from '../store'
import UserChecklist from '../users/UserChecklist.vue'
import UserPicker from '../users/UserPicker.vue'
import GroupLinks from './GroupLinks.vue'

const props = defineProps<{ id: string }>()
const { t } = useI18n(CONSOLE_TEXTS)
const { admin } = useConsole()
const router = useRouter()
const store = useAdminStore()
const queries = useQueryClient()
const id = toRef(props, 'id')
const group = useGroup(id)
const members = useGroupMembers(id)
const services = useServiceProviders()
const entitlements = useEntitlements()
const changeable = useFeature('GROUPS')
/** The directory decides the name and the members. Which services the group opens stays with the admin. */
const managed = computed(() => current.value?.managed === true)
const notice = ref<AdminNotice | null>(store.take())
const current = computed(() => group.data.value?.group)
const users = computed(() => members.data.value?.pages.flatMap((it) => it.users) ?? [])

const form = reactive({ name: '', description: '' })

function fill(read: VersionedGroup) {
  form.name = read.group.name
  form.description = read.group.description ?? ''
}

const { version, saved, save, submit, reload } = useVersionedForm(group, fill, (read) => admin.changeGroup(props.id, { ...form }, read), () => GROUPS)

function submitDetails() {
  notice.value = null
  submit()
}

/** The number of members, the way in on the card of a user and the groups of a service all follow from a change here. */
const refresh = () => Promise.all([GROUPS, SERVICE_PROVIDERS, USERS].map((queryKey) => queries.invalidateQueries({ queryKey })))

async function changing(change: Promise<unknown>, done?: AdminNotice) {
  await change
  if (done !== undefined) notice.value = done
  await refresh()
}

const remove = useChange(() => admin.deleteGroup(props.id), [], async () => {
  store.notice = { key: 'notice.groupDeleted', name: current.value?.name ?? props.id }
  await router.push({ name: 'groups' })
  queries.removeQueries({ queryKey: [...GROUPS, props.id] })
  await refresh()
})

function confirmRemoval() {
  notice.value = null
  return remove.mutateAsync(undefined)
}
</script>

<template>
  <BackLink :to="{ name: 'groups' }">{{ t('group.back') }}</BackLink>
  <p v-if="group.isPending.value && !group.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
  <Banner v-if="hasStatus(group.error.value, 404)" variant="danger" data-testid="no-such-group">{{ t('group.missing') }}</Banner>
  <ProblemMessage v-else :error="group.error.value" />
  <template v-if="current">
    <PageHeader :title="current.name" :description="current.description ?? undefined" data-testid="group-name">
      <template v-if="managed" #meta>
        <Badge data-testid="managed-badge">{{ t('directory.badge') }}</Badge>
      </template>
    </PageHeader>
    <div class="console-stack">
      <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>

      <Section anchor="services" :title="t('nav.serviceProviders')" :description="t('group.servicesDescription')">
        <ProblemMessage :error="services.error.value" />
        <GroupLinks
          :items="current.serviceProviders"
          :options="services.data.value ?? []"
          :pick-label="t('group.pickService')"
          :add-label="t('group.openService')"
          :empty="t('group.noServices')"
          :to="(service) => ({ name: 'service-provider', params: { id: service } })"
          :add="(service) => changing(admin.assignGroups(service, [id]))"
          :remove="(service) => changing(admin.unassignGroups(service, [id]))"
        />
      </Section>

      <Section anchor="members" :title="t('groups.members')" :description="t(managed ? 'group.managedMembers' : 'group.membersDescription')">
        <ProblemMessage :error="members.error.value" />
        <template v-if="members.data.value">
          <UserChecklist v-if="managed && users.length > 0" :users="users" />
          <UserChecklist
            v-else-if="users.length > 0"
            :users="users"
            :submit-label="t('group.removeSelected')"
            :save="(ids) => changing(admin.removeGroupMembers(id, ids), { key: 'notice.left', count: ids.length })"
            @started="notice = null"
          />
          <p v-else class="console-muted" data-testid="no-members">{{ t('group.nobody') }}</p>
          <div v-if="members.hasNextPage.value" class="console-actions">
            <Button :loading="members.isFetchingNextPage.value" @click="members.fetchNextPage()">{{ t('group.moreMembers') }}</Button>
          </div>
        </template>
      </Section>

      <Section v-if="entitlements.data.value && !managed" anchor="add" :title="t('group.add')" :description="t('group.addDescription')">
        <UserPicker
          v-if="changeable"
          :submit-label="t('group.addSelected')"
          :save="(ids) => changing(admin.addGroupMembers(id, ids), { key: 'notice.joined', count: ids.length })"
          @started="notice = null"
        />
        <div v-else class="console-actions">
          <HubAction :label="t('group.add')" reason="GROUPS" />
        </div>
      </Section>

      <Section v-if="changeable && !managed && version !== null" anchor="details" :title="t('group.details')">
        <form class="console-form group-details" data-testid="group-details" @submit.prevent="submitDetails">
          <Field id="group-name" v-model="form.name" :label="t('groups.name')" name="group-name" maxlength="200" autocomplete="off" required />
          <Field id="group-description" v-model="form.description" :label="t('groups.descriptionField')" name="group-description" maxlength="500" autocomplete="off" />
          <Banner v-if="hasStatus(save.error.value, PRECONDITION_FAILED)" variant="warning" data-testid="group-conflict">
            {{ t('group.conflict') }}
            <Button @click="reload">{{ t('group.loadCurrent') }}</Button>
          </Banner>
          <Banner v-else-if="hasStatus(save.error.value, 409)" variant="danger">{{ t('refused.groupName') }}</Banner>
          <ProblemMessage v-else :error="save.error.value" :rejected="t('refused.group')" />
          <Banner v-if="saved" variant="success" data-testid="group-saved">{{ t('group.saved') }}</Banner>
          <div class="console-actions">
            <Button type="submit" :loading="save.isPending.value">{{ t('group.save') }}</Button>
          </div>
        </form>
      </Section>

      <RouterLink :to="journalOf({ type: 'GROUP', id: current.id })" data-testid="group-journal">{{ t('group.journal') }}</RouterLink>

      <Section v-if="!managed" anchor="danger" :title="t('page.dangerZone')" danger>
        <DangerRow :description="t('group.deleteDescription')">
          <ConfirmDialog :title="t('group.deleteTitle', { name: current.name })" :confirm-label="t('group.deleteConfirm')" :action="confirmRemoval" danger>
            <template #trigger>
              <Button variant="danger">{{ t('group.delete') }}</Button>
            </template>
            <p>{{ t('group.deleteConsequence') }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" />
            </template>
          </ConfirmDialog>
        </DangerRow>
      </Section>
    </div>
  </template>
</template>

<style scoped>
.group-details {
  max-width: 32rem;
}
</style>
