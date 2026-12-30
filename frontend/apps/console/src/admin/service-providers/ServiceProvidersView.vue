<script setup lang="ts">
import { lacksFeature, type ServiceProviderSummary } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DataList, Dialog, Field, PageHeader, Section, useI18n, type DataColumn, type MenuItem } from '@idp/ui'
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import {
  hasStatus,
  journalOf,
  MAX_METADATA_BYTES,
  MAX_METADATA_KIB,
  metadataTooLarge,
  SERVICE_PROVIDERS,
  USERS,
  useServiceProviders,
} from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'
import { noticeText, useAdminStore } from '../store'

const { admin } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const router = useRouter()
const store = useAdminStore()
const entitlements = useEntitlements()
const connects = useFeature('CUSTOM_APPS')
const notice = ref(store.take())
const providers = useServiceProviders()

const connecting = ref(false)
const name = ref('')
const metadata = ref<File | null>(null)
const tooLarge = ref(false)

function picked(event: Event) {
  metadata.value = (event.target as HTMLInputElement).files?.[0] ?? null
  tooLarge.value = false
}

const register = useChange(
  (upload: { name: string; file: File }) => admin.registerServiceProvider(upload.name, upload.file),
  [SERVICE_PROVIDERS],
  async (id) => {
    store.notice = { key: 'notice.connected', name: name.value.trim() }
    await router.push({ name: 'service-provider', params: { id } })
  },
)

function submit() {
  notice.value = null
  register.reset()
  const file = metadata.value
  if (file === null) return
  tooLarge.value = file.size > MAX_METADATA_BYTES
  if (!tooLarge.value) register.mutate({ name: name.value.trim(), file })
}

/** A refusal for the plan opens its explanation, which takes the place of the form, so the page keeps the reason. */
watch(
  () => store.refusal,
  (refusal) => {
    if (refusal !== null) connecting.value = false
  },
)
const refused = computed(() => (lacksFeature(register.error.value) ? register.error.value : null))

watch(connecting, (open) => {
  if (!open) return
  register.reset()
  name.value = ''
  metadata.value = null
  tooLarge.value = false
})

const removing = ref<ServiceProviderSummary | null>(null)
const confirmingRemoval = computed({
  get: () => removing.value !== null,
  set: (open) => {
    if (!open) removing.value = null
  },
})
const remove = useChange((provider: ServiceProviderSummary) => admin.removeServiceProvider(provider.id), [SERVICE_PROVIDERS, USERS], () => {
  if (removing.value !== null) notice.value = { key: 'notice.removed', name: removing.value.name }
})

function confirmRemoval() {
  notice.value = null
  return removing.value === null ? Promise.resolve() : remove.mutateAsync(removing.value)
}

const columns = computed<DataColumn<ServiceProviderSummary>[]>(() => [
  { key: 'name', label: t('services.name') },
  { key: 'entityId', label: t('services.entityId'), value: (it) => it.entityId },
])

/** Removing stays open on every plan, so a service connected under a former plan can always go. A product goes with the platform alone. */
const actionsOf = (provider: ServiceProviderSummary): MenuItem[] => [
  { label: t('services.journal'), select: () => void router.push(journalOf({ type: 'SERVICE_PROVIDER', id: provider.id })) },
  ...(provider.product
    ? []
    : [
        {
          label: t('services.remove'),
          danger: true,
          select: () => {
            removing.value = provider
          },
        },
      ]),
]
</script>

<template>
  <PageHeader :title="t('nav.serviceProviders')" :description="t('services.description')">
    <template v-if="entitlements.data.value" #actions>
      <HubAction v-if="!connects" :label="t('services.connect')" reason="CUSTOM_APPS" variant="primary" />
      <Dialog
        v-else
        v-model:open="connecting"
        :title="t('services.connect')"
        :description="t('services.connectDescription', { kib: MAX_METADATA_KIB })"
      >
        <template #trigger>
          <Button variant="primary">{{ t('services.connect') }}</Button>
        </template>
        <form class="console-form" data-testid="import-form" @submit.prevent="submit">
          <Field id="sp-name" v-model="name" :label="t('services.name')" name="sp-name" type="text" maxlength="200" autocomplete="off" required />
          <Field id="sp-metadata" :label="t('services.metadataFile')">
            <template #default="{ control }">
              <input
                v-bind="control"
                name="sp-metadata"
                type="file"
                accept=".xml,application/samlmetadata+xml,application/xml,text/xml"
                required
                @change="picked"
              />
            </template>
          </Field>
          <Banner v-if="tooLarge || hasStatus(register.error.value, 413)" variant="danger">{{ metadataTooLarge(t) }}</Banner>
          <Banner v-else-if="hasStatus(register.error.value, 409)" variant="danger">{{ t('refused.entityIdTaken') }}</Banner>
          <ProblemMessage v-else :error="register.error.value" :rejected="t('refused.metadata')" />
          <div class="console-actions">
            <Button type="submit" variant="primary" :loading="register.isPending.value">{{ t('services.connectSubmit') }}</Button>
          </div>
        </form>
      </Dialog>
    </template>
  </PageHeader>

  <div class="console-stack">
    <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>
    <ProblemMessage v-if="!connecting" :error="refused" />

    <Section :title="t('services.list')">
      <ProblemMessage :error="providers.error.value" />
      <p v-if="providers.isPending.value && !providers.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <template v-if="providers.data.value">
        <DataList
          :label="t('services.list')"
          :columns="columns"
          :rows="providers.data.value"
          :row-key="(it) => it.id"
          :row-name="(it) => it.name"
          :actions="actionsOf"
          row-test-id="service-provider-item"
          :empty-title="t('services.none')"
          empty-test-id="no-service-providers"
        >
          <template #cell-name="{ row }">
            <span class="service-name">
              <RouterLink :to="{ name: 'service-provider', params: { id: row.id } }">{{ row.name }}</RouterLink>
              <Badge v-if="row.product" data-testid="product-badge">{{ t('services.product') }}</Badge>
              <Badge v-if="!row.enabled" variant="warning" data-testid="stopped-badge">{{ t('services.stopped') }}</Badge>
            </span>
          </template>
        </DataList>
      </template>
    </Section>

    <Section :title="t('nav.signingKeys')" :description="t('keys.offer')">
      <RouterLink :to="{ name: 'signing-keys' }" data-testid="signing-keys-link">{{ t('keys.open') }}</RouterLink>
    </Section>
  </div>

  <ConfirmDialog
    v-model:open="confirmingRemoval"
    :title="t('services.removeTitle', { name: removing?.name ?? '' })"
    :confirm-label="t('services.removeConfirm')"
    :action="confirmRemoval"
    danger
  >
    <p>{{ t('services.removeConsequence') }}</p>
    <template #error="{ error }">
      <ProblemMessage :error="error" />
    </template>
  </ConfirmDialog>
</template>

<style scoped>
.service-name {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
</style>
