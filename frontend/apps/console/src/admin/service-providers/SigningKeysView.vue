<script setup lang="ts">
import type { SigningKey } from '@idp/api-client'
import { Badge, Banner, Button, ConfirmDialog, DataList, PageHeader, Section, useI18n, type DataColumn, type MenuItem } from '@idp/ui'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, nextTick, ref, useTemplateRef } from 'vue'
import BackLink from '../../components/BackLink.vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import { hasStatus, SIGNING_KEYS, useSigningKeys } from '../admin'
import { noticeText, type AdminNotice } from '../store'

const { admin, browser } = useConsole()
const { t, d } = useI18n(CONSOLE_TEXTS)
const queries = useQueryClient()
const keys = useSigningKeys()
const notice = ref<AdminNotice | null>(null)
const metadata = computed(() => `https://${browser.host}/saml/metadata`)
const rotating = computed(() => keys.data.value?.some((it) => it.status === 'NEXT') ?? false)
const completing = ref(false)
const header = useTemplateRef<InstanceType<typeof PageHeader>>('header')

const start = useChange(() => admin.startKeyRotation(), [SIGNING_KEYS], () => {
  notice.value = { key: 'notice.rotationStarted' }
})
const complete = useChange(() => admin.completeKeyRotation(), [SIGNING_KEYS], () => {
  notice.value = { key: 'notice.rotationCompleted' }
})

/** A conflict means another admin started or completed a rotation meanwhile, so the page shows the keys as they are now. */
async function refused(error: unknown) {
  if (hasStatus(error, 409)) await queries.invalidateQueries({ queryKey: SIGNING_KEYS })
}

function startRotation() {
  notice.value = null
  complete.reset()
  start.mutate(undefined, { onError: refused })
}

/**
 * A conflict closes the dialog: there is no rotation left to complete, and the page says so beside the keys as they are now. The keys
 * are read anew before the dialog could close itself, and without a next key it is gone with its trigger, so it is closed here and
 * the heading takes the focus.
 */
async function completeRotation() {
  notice.value = null
  start.reset()
  try {
    await complete.mutateAsync(undefined)
  } catch (error) {
    if (!hasStatus(error, 409)) throw error
    await refused(error)
  }
  completing.value = false
  await nextTick()
  header.value?.focus()
}

const columns = computed<DataColumn<SigningKey>[]>(() => [
  { key: 'status', label: t('keys.status') },
  { key: 'fingerprint', label: t('keys.fingerprint') },
  { key: 'created', label: t('keys.created'), nowrap: true, value: (it) => d(it.createdAt) },
  { key: 'validUntil', label: t('keys.validUntil'), nowrap: true, value: (it) => d(it.notAfter) },
])

const actionsOf = (key: SigningKey): MenuItem[] =>
  key.status === 'NEXT'
    ? [
        {
          label: t('keys.complete'),
          select: () => {
            completing.value = true
          },
        },
      ]
    : []
</script>

<template>
  <BackLink :to="{ name: 'service-providers' }">{{ t('keys.back') }}</BackLink>
  <PageHeader ref="header" :title="t('nav.signingKeys')" :description="t('keys.description')">
    <template v-if="keys.data.value" #actions>
      <ConfirmDialog
        v-if="rotating"
        v-model:open="completing"
        :title="t('keys.completeTitle')"
        :confirm-label="t('keys.completeConfirm')"
        :action="completeRotation"
        danger
      >
        <template #trigger>
          <Button variant="primary">{{ t('keys.complete') }}</Button>
        </template>
        <p>{{ t('keys.completeConsequence') }}</p>
        <template #error="{ error }">
          <ProblemMessage :error="error" />
        </template>
      </ConfirmDialog>
      <Button v-else variant="primary" :loading="start.isPending.value" @click="startRotation">{{ t('keys.start') }}</Button>
    </template>
  </PageHeader>

  <div class="console-stack">
    <Banner v-if="notice" variant="success" data-testid="admin-notice">{{ noticeText(t, notice) }}</Banner>
    <Banner v-if="hasStatus(start.error.value, 409)" variant="danger">{{ t('refused.rotationInProgress') }}</Banner>
    <Banner v-else-if="hasStatus(complete.error.value, 409)" variant="danger">{{ t('refused.noRotation') }}</Banner>
    <ProblemMessage v-if="!hasStatus(start.error.value, 409)" :error="start.error.value" />

    <Section :title="t('keys.metadata')" :description="t('keys.metadataDescription')">
      <a :href="metadata" class="keys-metadata" data-testid="metadata-url">{{ metadata }}</a>
    </Section>

    <Section anchor="keys" :title="t('keys.list')" :description="rotating ? t('keys.completeDescription') : t('keys.startDescription')">
      <ProblemMessage :error="keys.error.value" />
      <p v-if="keys.isPending.value && !keys.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
      <DataList
        v-if="keys.data.value"
        :label="t('keys.list')"
        :columns="columns"
        :rows="keys.data.value"
        :row-key="(it) => it.id"
        :row-name="(it) => t(`keys.${it.status}` as const)"
        :actions="actionsOf"
        row-test-id="signing-key"
        :row-status="(it) => it.status"
        :empty-title="t('keys.none')"
      >
        <template #cell-status="{ row }">
          <Badge :variant="row.status === 'ACTIVE' ? 'success' : 'accent'">{{ t(`keys.${row.status}` as const) }}</Badge>
        </template>
        <template #cell-fingerprint="{ row }">
          <code class="keys-fingerprint" data-testid="key-fingerprint">{{ row.sha256Fingerprint }}</code>
        </template>
      </DataList>
    </Section>
  </div>
</template>

<style scoped>
.keys-metadata {
  overflow-wrap: anywhere;
}

.keys-fingerprint {
  font-size: var(--text-xs);
  overflow-wrap: anywhere;
}
</style>
