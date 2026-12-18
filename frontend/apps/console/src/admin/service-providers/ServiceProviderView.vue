<script setup lang="ts">
import { PRECONDITION_FAILED, type Role, type SpSettings, type UserStatus, type VersionedServiceProvider } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, Field, PageHeader, Section, useI18n } from '@idp/ui'
import { ArrowLeft } from '@lucide/vue'
import { useMutation, useQueryClient } from '@tanstack/vue-query'
import { computed, reactive, ref, toRef } from 'vue'
import { useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { useDates } from '../../format'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import {
  assignedUsersKey,
  ATTRIBUTES,
  attributeOf,
  hasStatus,
  journalOf,
  MAX_USERS_PER_CALL,
  NAME_ID_FORMATS,
  nameIdFormatOf,
  roleOf,
  SERVICE_PROVIDERS,
  SIGNATURE_ALGORITHMS,
  signatureAlgorithmOf,
  SIGNED_PARTS,
  signedPartOf,
  statusBadgeOf,
  statusOf,
  useAssignedUsers,
  USERS,
  useServiceProvider,
  useVersionedForm,
} from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import ReadOnlySettings, { type ReadOnlySetting } from '../hub/ReadOnlySettings.vue'
import { noticeText, useAdminStore, type AdminNotice } from '../store'

const props = defineProps<{ id: string }>()
const dateOf = useDates()
const { t } = useI18n(CONSOLE_TEXTS)

const { admin } = useConsole()
const router = useRouter()
const store = useAdminStore()
const queries = useQueryClient()
const id = toRef(props, 'id')
const provider = useServiceProvider(id)
const assigned = useAssignedUsers(id)
const notice = ref<AdminNotice | null>(store.take())
const current = computed(() => provider.data.value?.serviceProvider)
const entitlements = useEntitlements()
const configurable = useFeature('CUSTOM_APPS')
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

/** The settings as saved, for a plan without `CUSTOM_APPS`: they stay in effect, and there is no free way back to the defaults. */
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

const revoking = ref<string[]>([])
const revoke = useChange(
  (ids: string[]) => admin.unassignUsers(props.id, ids),
  usersOfProvider,
  () => {
    notice.value = { key: 'notice.revoked', count: revoking.value.length }
    revoking.value = []
  },
)

interface Picked {
  id: string
  email: string
  role: Role
  status: UserStatus
}

const wanted = ref('')
const picked = ref<Picked[]>([])
const notFound = ref<string | null>(null)
const search = useMutation({
  mutationFn: (email: string) => admin.searchUsers(email),
  onSuccess: (users, email) => {
    const user = users[0]
    if (user === undefined) {
      notFound.value = email
      return
    }
    if (!picked.value.some((it) => it.id === user.id)) picked.value.push({ ...user, email })
    wanted.value = ''
  },
})

function find() {
  notFound.value = null
  search.mutate(wanted.value.trim())
}

function leaveOut(user: string) {
  picked.value = picked.value.filter((it) => it.id !== user)
}

const assign = useChange(
  (ids: string[]) => admin.assignUsers(props.id, ids),
  usersOfProvider,
  () => {
    notice.value = { key: 'notice.assigned', count: picked.value.length }
    picked.value = []
  },
)

function act<V>(action: { mutate: (variables: V) => void }, variables: V) {
  notice.value = null
  action.mutate(variables)
}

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
  <RouterLink class="service-back" :to="{ name: 'service-providers' }">
    <ArrowLeft :size="16" aria-hidden="true" />
    {{ t('service.back') }}
  </RouterLink>
  <p v-if="provider.isPending.value && !provider.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
  <Banner v-if="hasStatus(provider.error.value, 404)" variant="danger" data-testid="no-such-service-provider">{{ t('service.missing') }}</Banner>
  <ProblemMessage v-else :error="provider.error.value" />
  <template v-if="current">
    <PageHeader :title="current.name" class="service-header" data-testid="sp-name" />
    <div class="console-stack">
      <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>

      <Section :title="t('service.details')">
        <dl class="service-details">
          <div class="service-details__item">
            <dt>{{ t('services.entityId') }}</dt>
            <dd data-testid="sp-entity-id">{{ current.entityId }}</dd>
          </div>
          <div class="service-details__item">
            <dt>{{ t('service.requestsSigned') }}</dt>
            <dd data-testid="sp-requests-signed">{{ current.authnRequestsSigned ? t('service.requestsSignedYes') : t('service.requestsSignedNo') }}</dd>
          </div>
          <div class="service-details__item">
            <dt>{{ t('service.acs') }}</dt>
            <dd>
              <ul class="service-values">
                <li v-for="endpoint in current.acs" :key="endpoint.index" data-testid="sp-acs">
                  {{ endpoint.isDefault ? t('service.acsDefault', { url: endpoint.url }) : endpoint.url }}
                </li>
              </ul>
            </dd>
          </div>
          <div class="service-details__item">
            <dt>{{ t('service.certificates') }}</dt>
            <dd>
              <ul v-if="current.signingCertificates.length > 0" class="service-values">
                <li v-for="certificate in current.signingCertificates" :key="certificate.sha256Fingerprint" data-testid="sp-certificate">
                  <code>{{ certificate.sha256Fingerprint }}</code>
                  <span class="console-muted">{{ t('service.validUntil', { date: dateOf(certificate.notAfter) }) }}</span>
                </li>
              </ul>
              <span v-else>{{ t('service.noCertificates') }}</span>
            </dd>
          </div>
        </dl>
        <RouterLink :to="journalOf({ type: 'SERVICE_PROVIDER', id: current.id })" data-testid="sp-journal">{{ t('services.journal') }}</RouterLink>
      </Section>

      <Section v-if="entitlements.data.value" :title="t('service.settings')" :description="t('service.settingsDescription')">
        <form v-if="configurable && version !== null" class="console-form service-settings" data-testid="settings-form" @submit.prevent="submitSettings">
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
        <ReadOnlySettings v-else-if="!configurable" feature="CUSTOM_APPS" :settings="savedSettings">
          <p class="console-muted" data-testid="free-actions-note">{{ t('service.freeActions') }}</p>
        </ReadOnlySettings>
      </Section>

      <Section :title="t('service.users')" :description="t('service.usersDescription')">
        <ProblemMessage :error="assigned.error.value" />
        <template v-if="assigned.data.value">
          <form v-if="assigned.data.value.length > 0" class="console-form" data-testid="revoke-form" @submit.prevent="act(revoke, revoking)">
            <ul class="service-users">
              <li v-for="user in assigned.data.value" :key="user.id" class="service-user" data-testid="assigned-user">
                <input :id="`revoke-${user.id}`" v-model="revoking" type="checkbox" name="revoke" :value="user.id" />
                <span class="service-user__text">
                  <label :for="`revoke-${user.id}`" class="service-user__id">{{ t('service.user', { id: user.id }) }}</label>
                  <span class="service-user__marks">
                    <Badge>{{ roleOf(t, user.role) }}</Badge>
                    <Badge :variant="statusBadgeOf(user.status)">{{ statusOf(t, user.status) }}</Badge>
                    <RouterLink :to="{ name: 'user', params: { id: user.id } }">{{ t('service.card') }}</RouterLink>
                  </span>
                </span>
              </li>
            </ul>
            <ProblemMessage :error="revoke.error.value" />
            <div class="console-actions">
              <Button type="submit" :loading="revoke.isPending.value" :disabled="revoking.length === 0">{{ t('service.revoke') }}</Button>
            </div>
          </form>
          <p v-else class="console-muted" data-testid="no-assigned-users">{{ t('service.nobody') }}</p>
        </template>
      </Section>

      <Section v-if="entitlements.data.value" :title="t('service.assign')" :description="t('service.assignDescription')">
        <template v-if="assignable">
          <form class="console-form service-pick" data-testid="pick-form" @submit.prevent="find">
            <Field id="pick-email" v-model="wanted" :label="t('service.pickEmail')" name="pick-email" type="email" autocomplete="off" required />
            <div class="console-actions">
              <Button type="submit" :loading="search.isPending.value" :disabled="picked.length >= MAX_USERS_PER_CALL">{{ t('service.add') }}</Button>
            </div>
          </form>
          <ProblemMessage :error="search.error.value" />
          <p v-if="notFound !== null" class="console-muted" data-testid="pick-no-user">{{ t('users.noUser', { email: notFound }) }}</p>
          <template v-if="picked.length > 0">
            <ul class="service-users">
              <li v-for="user in picked" :key="user.id" class="service-user" data-testid="picked-user">
                <span class="service-user__text">
                  <span class="service-user__id">{{ user.email }}</span>
                  <span class="service-user__marks">
                    <Badge>{{ roleOf(t, user.role) }}</Badge>
                    <Badge :variant="statusBadgeOf(user.status)">{{ statusOf(t, user.status) }}</Badge>
                  </span>
                </span>
                <Button @click="leaveOut(user.id)">{{ t('service.leaveOut') }}</Button>
              </li>
            </ul>
            <Banner v-if="hasStatus(assign.error.value, 404)" variant="danger">{{ t('refused.userGone') }}</Banner>
            <ProblemMessage v-else :error="assign.error.value" />
            <div class="console-actions">
              <Button variant="primary" :loading="assign.isPending.value" @click="act(assign, picked.map((it) => it.id))">
                {{ t('service.assignSelected') }}
              </Button>
            </div>
          </template>
        </template>
        <div v-else class="console-actions">
          <HubAction :label="t('service.assign')" reason="CONSOLE_USERS" />
        </div>
      </Section>

      <Section :title="t('page.dangerZone')" class="danger-zone">
        <div class="danger-row">
          <p class="console-muted">{{ t('service.removeDescription') }}</p>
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
        </div>
      </Section>
    </div>
  </template>
</template>

<style scoped>
.service-back {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  min-height: var(--target-min);
  margin-bottom: var(--space-2);
}

.service-header :deep(h1) {
  overflow-wrap: anywhere;
}

.service-details {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.service-details__item {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.service-details__item dt {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.service-details__item dd {
  overflow-wrap: anywhere;
}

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

.service-settings,
.service-pick {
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

.service-users {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: 0;
  list-style: none;
}

.service-user {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.service-user__text {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.service-user__id {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.service-user__marks {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}

.danger-zone {
  border-color: var(--color-danger-border);
}

.danger-row {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}

@media (min-width: 640px) {
  .service-details__item {
    display: grid;
    grid-template-columns: minmax(10rem, 1fr) 3fr;
    gap: var(--space-4);
  }

  .danger-row {
    flex-direction: row;
    align-items: center;
    justify-content: space-between;
    gap: var(--space-4);
  }

  .danger-row > :deep(button) {
    flex: none;
  }
}
</style>
