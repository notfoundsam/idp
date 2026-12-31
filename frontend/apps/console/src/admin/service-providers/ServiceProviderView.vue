<script setup lang="ts">
import { PRECONDITION_FAILED, type SpSettings, type VersionedServiceProvider } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DescriptionList, Field, PageHeader, Section, useI18n } from '@idp/ui'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, reactive, ref, toRef } from 'vue'
import { useRouter } from 'vue-router'
import BackLink from '../../components/BackLink.vue'
import DangerRow from '../../components/DangerRow.vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange, type QueryKeys } from '../../queries'
import {
  assignedGroupsKey,
  assignedUsersKey,
  ATTRIBUTES,
  attributeOf,
  GROUPS,
  hasStatus,
  journalOf,
  NAME_ID_FORMATS,
  nameIdFormatOf,
  SERVICE_PROVIDERS,
  SIGNATURE_ALGORITHMS,
  signatureAlgorithmOf,
  SIGNED_PARTS,
  signedPartOf,
  useAssignedGroups,
  useAssignedUsers,
  useGroups,
  USERS,
  useServiceProvider,
  useVersionedForm,
} from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import GroupLinks from '../groups/GroupLinks.vue'
import HubAction from '../hub/HubAction.vue'
import ReadOnlySettings, { type ReadOnlySetting } from '../hub/ReadOnlySettings.vue'
import { noticeText, useAdminStore, type AdminNotice } from '../store'
import UserChecklist from '../users/UserChecklist.vue'
import UserPicker from '../users/UserPicker.vue'

const props = defineProps<{ id: string }>()
const { t, d } = useI18n(CONSOLE_TEXTS)

const { admin } = useConsole()
const router = useRouter()
const store = useAdminStore()
const queries = useQueryClient()
const id = toRef(props, 'id')
const provider = useServiceProvider(id)
const assigned = useAssignedUsers(id)
const assignedUsers = computed(() => assigned.data.value?.pages.flatMap((page) => page.users) ?? [])
const assignedGroups = useAssignedGroups(id)
const groups = useGroups()
const notice = ref<AdminNotice | null>(store.take())
const current = computed(() => provider.data.value?.serviceProvider)
const entitlements = useEntitlements()
const configurable = useFeature('CUSTOM_APPS')
/** The platform changes and removes a product, on every plan. */
const product = computed(() => current.value?.product === true)
/** The settings as saved: a choice not saved yet refuses nobody. */
const needsEmail = computed(() => current.value?.settings.nameIdFormat === 'EMAIL')
const assignable = useFeature('CONSOLE_USERS')

const form = reactive<SpSettings>({ nameIdFormat: 'PERSISTENT', signedPart: 'ASSERTION', signatureAlgorithm: 'RSA_PSS_SHA256', attributes: [] })

function fill(read: VersionedServiceProvider) {
  const settings = read.serviceProvider.settings
  form.nameIdFormat = settings.nameIdFormat
  form.signedPart = settings.signedPart
  form.signatureAlgorithm = settings.signatureAlgorithm
  form.attributes = [...settings.attributes]
}

const { version, saved, save, submit, reload } = useVersionedForm(
  provider,
  fill,
  (read) =>
    admin.saveServiceProviderSettings(props.id, { ...form, attributes: ATTRIBUTES.filter((it) => form.attributes.includes(it)) }, read),
  () => [...SERVICE_PROVIDERS, props.id],
)

function submitSettings() {
  notice.value = null
  submit()
}

/**
 * The settings as saved, for a plan without `CUSTOM_APPS` or one not read: they stay in effect, and there is no free way back to the
 * defaults.
 */
const savedSettings = computed<ReadOnlySetting[]>(() => {
  const settings = current.value?.settings
  if (settings === undefined) return []
  const attributes = ATTRIBUTES.filter((it) => settings.attributes.includes(it)).map((it) => attributeOf(t, it))
  return [
    { label: t('service.nameId'), value: nameIdFormatOf(t, settings.nameIdFormat) },
    { label: t('service.signedPart'), value: signedPartOf(t, settings.signedPart) },
    { label: t('service.algorithm'), value: signatureAlgorithmOf(t, settings.signatureAlgorithm) },
    { label: t('service.attributes'), value: attributes.length > 0 ? attributes.join(', ') : t('service.noAttributes') },
  ]
})

const usersOfProvider = () => [assignedUsersKey(props.id), USERS]

async function changing(change: Promise<unknown>, stale: QueryKeys, done?: AdminNotice) {
  await change
  if (done !== undefined) notice.value = done
  await Promise.all(stale.map((queryKey) => queries.invalidateQueries({ queryKey })))
}

/** The groups of a service also show on their own pages, and as a way in on the cards of users. */
const groupsOfProvider = () => [assignedGroupsKey(props.id), GROUPS, USERS]

/** The card leaves the cache, so going back to it shows that the service is gone rather than what it was. */
const remove = useChange(() => admin.removeServiceProvider(props.id), [], async () => {
  store.notice = { key: 'notice.removed', name: current.value?.name ?? props.id }
  await router.push({ name: 'service-providers' })
  queries.removeQueries({ queryKey: [...SERVICE_PROVIDERS, props.id] })
  await Promise.all([SERVICE_PROVIDERS, USERS].map((queryKey) => queries.invalidateQueries({ queryKey })))
})

function confirmRemoval() {
  notice.value = null
  return remove.mutateAsync(undefined)
}
</script>

<template>
  <BackLink :to="{ name: 'service-providers' }">{{ t('service.back') }}</BackLink>
  <p v-if="provider.isPending.value && !provider.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
  <Banner v-if="hasStatus(provider.error.value, 404)" variant="danger" data-testid="no-such-service-provider">{{ t('service.missing') }}</Banner>
  <ProblemMessage v-else :error="provider.error.value" />
  <template v-if="current">
    <PageHeader :title="current.name" data-testid="sp-name">
      <template v-if="product" #meta>
        <Badge data-testid="product-badge">{{ t('services.product') }}</Badge>
      </template>
    </PageHeader>
    <div class="console-stack">
      <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>
      <Banner v-if="!current.enabled" variant="warning" data-testid="product-stopped">{{ t('service.stopped') }}</Banner>

      <Section :title="t(product ? 'service.productDetails' : 'service.details')">
        <DescriptionList>
          <div>
            <dt>{{ t('services.entityId') }}</dt>
            <dd data-testid="sp-entity-id">{{ current.entityId }}</dd>
          </div>
          <div>
            <dt>{{ t('service.requestsSigned') }}</dt>
            <dd data-testid="sp-requests-signed">{{ current.authnRequestsSigned ? t('service.requestsSignedYes') : t('service.requestsSignedNo') }}</dd>
          </div>
          <div>
            <dt>{{ t('service.acs') }}</dt>
            <dd>
              <ul class="service-values">
                <li v-for="endpoint in current.acs" :key="endpoint.index" data-testid="sp-acs">
                  {{ endpoint.isDefault ? t('service.acsDefault', { url: endpoint.url }) : endpoint.url }}
                </li>
              </ul>
            </dd>
          </div>
          <div>
            <dt>{{ t('service.certificates') }}</dt>
            <dd>
              <ul v-if="current.signingCertificates.length > 0" class="service-values">
                <li v-for="certificate in current.signingCertificates" :key="certificate.sha256Fingerprint" data-testid="sp-certificate">
                  <code>{{ certificate.sha256Fingerprint }}</code>
                  <span class="console-muted">{{ t('service.validUntil', { date: d(certificate.notAfter) }) }}</span>
                </li>
              </ul>
              <span v-else>{{ t('service.noCertificates') }}</span>
            </dd>
          </div>
        </DescriptionList>
        <RouterLink :to="journalOf({ type: 'SERVICE_PROVIDER', id: current.id })" data-testid="sp-journal">{{ t('services.journal') }}</RouterLink>
      </Section>

      <Section anchor="settings" :title="t('service.settings')" :description="t('service.settingsDescription')">
        <template v-if="product">
          <p class="console-muted" data-testid="product-note">{{ t('service.productNote') }}</p>
          <DescriptionList data-testid="product-settings">
            <div v-for="setting in savedSettings" :key="setting.label">
              <dt>{{ setting.label }}</dt>
              <dd>{{ setting.value }}</dd>
            </div>
          </DescriptionList>
        </template>
        <form v-else-if="configurable && version !== null" class="console-form service-settings" data-testid="settings-form" @submit.prevent="submitSettings">
          <Field id="sp-name-id" :label="t('service.nameId')">
            <template #default="{ control }">
              <select v-bind="control" v-model="form.nameIdFormat" name="name-id">
                <option v-for="option in NAME_ID_FORMATS" :key="option" :value="option">{{ nameIdFormatOf(t, option) }}</option>
              </select>
            </template>
          </Field>
          <Field id="sp-signed-part" :label="t('service.signedPart')">
            <template #default="{ control }">
              <select v-bind="control" v-model="form.signedPart" name="signed-part">
                <option v-for="option in SIGNED_PARTS" :key="option" :value="option">{{ signedPartOf(t, option) }}</option>
              </select>
            </template>
          </Field>
          <Field id="sp-algorithm" :label="t('service.algorithm')">
            <template #default="{ control }">
              <select v-bind="control" v-model="form.signatureAlgorithm" name="algorithm">
                <option v-for="option in SIGNATURE_ALGORITHMS" :key="option" :value="option">{{ signatureAlgorithmOf(t, option) }}</option>
              </select>
            </template>
          </Field>
          <fieldset class="service-attributes">
            <legend class="service-attributes__legend">{{ t('service.attributes') }}</legend>
            <label v-for="attribute in ATTRIBUTES" :key="attribute" class="service-check">
              <input v-model="form.attributes" type="checkbox" name="attributes" :value="attribute" />
              {{ attributeOf(t, attribute) }}
            </label>
          </fieldset>
          <Banner v-if="hasStatus(save.error.value, PRECONDITION_FAILED)" variant="danger" data-testid="settings-conflict">
            {{ t('service.conflict') }}
            <template #actions>
              <Button :disabled="provider.isFetching.value" @click="reload">{{ t('service.loadCurrent') }}</Button>
            </template>
          </Banner>
          <ProblemMessage v-else :error="save.error.value" />
          <Banner v-if="saved" variant="success" data-testid="settings-saved">{{ t('service.saved') }}</Banner>
          <div class="console-actions">
            <Button type="submit" variant="primary" :loading="save.isPending.value">{{ t('service.save') }}</Button>
          </div>
        </form>
        <ReadOnlySettings v-else-if="!configurable" :feature="entitlements.data.value ? 'CUSTOM_APPS' : null" :settings="savedSettings">
          <p class="console-muted" data-testid="free-actions-note">{{ t('service.freeActions') }}</p>
        </ReadOnlySettings>
      </Section>

      <Section anchor="users" :title="t('service.users')" :description="t('service.usersDescription')">
        <p v-if="needsEmail" class="console-muted" data-testid="needs-email">
          {{ t('service.needsEmail') }}
          <RouterLink :to="{ name: 'users', query: { service: id } }">{{ t('service.everyoneIn') }}</RouterLink>
        </p>
        <ProblemMessage :error="assigned.error.value" />
        <template v-if="assigned.data.value">
          <UserChecklist
            v-if="assignedUsers.length > 0"
            :users="assignedUsers"
            :needs-email="needsEmail"
            :submit-label="t('service.revoke')"
            :save="(ids) => changing(admin.unassignUsers(id, ids), usersOfProvider(), { key: 'notice.revoked', count: ids.length })"
            @started="notice = null"
          />
          <p v-else class="console-muted" data-testid="no-assigned-users">{{ t('service.nobody') }}</p>
          <div v-if="assigned.hasNextPage.value" class="console-actions">
            <Button :loading="assigned.isFetchingNextPage.value" @click="assigned.fetchNextPage()">{{ t('users.more') }}</Button>
          </div>
        </template>
      </Section>

      <Section v-if="entitlements.data.value" anchor="assign" :title="t('service.assign')" :description="t('service.assignDescription')">
        <UserPicker
          v-if="assignable"
          :submit-label="t('service.assignSelected')"
          :save="(ids) => changing(admin.assignUsers(id, ids), usersOfProvider(), { key: 'notice.assigned', count: ids.length })"
          @started="notice = null"
        />
        <div v-else class="console-actions">
          <HubAction :label="t('service.assign')" reason="CONSOLE_USERS" />
        </div>
      </Section>

      <Section anchor="groups" :title="t('nav.groups')" :description="t('service.groupsDescription')">
        <ProblemMessage :error="assignedGroups.error.value ?? groups.error.value" />
        <GroupLinks
          v-if="assignedGroups.data.value"
          :items="assignedGroups.data.value"
          :options="groups.data.value ?? []"
          :pick-label="t('service.pickGroup')"
          :add-label="t('service.letGroupIn')"
          :empty="t('service.noGroups')"
          :to="(group) => ({ name: 'group', params: { id: group } })"
          :add="(group) => changing(admin.assignGroups(id, [group]), groupsOfProvider())"
          :remove="(group) => changing(admin.unassignGroups(id, [group]), groupsOfProvider())"
        />
      </Section>

      <Section :title="t('provisioning.section')" :description="t('provisioning.sectionDescription')">
        <RouterLink :to="{ name: 'provisioning', params: { id: current.id } }" data-testid="provisioning-link">{{ t('provisioning.open') }}</RouterLink>
      </Section>

      <Section v-if="!product" anchor="danger" :title="t('page.dangerZone')" danger>
        <DangerRow :description="t('service.removeDescription')">
          <ConfirmDialog
            :title="t('services.removeTitle', { name: current.name })"
            :confirm-label="t('services.removeConfirm')"
            :action="confirmRemoval"
            danger
          >
            <template #trigger>
              <Button variant="danger">{{ t('services.remove') }}</Button>
            </template>
            <p>{{ t('services.removeConsequence') }}</p>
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
.service-values {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  padding: 0;
  list-style: none;
}

.service-values li {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1) var(--space-2);
}

.service-settings {
  max-width: 32rem;
}

.service-attributes {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: 0;
  border: 0;
}

.service-attributes__legend {
  margin-bottom: var(--space-2);
  font-weight: var(--weight-medium);
}

.service-check {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--target-min);
}
</style>
