<script setup lang="ts">
import { PRECONDITION_FAILED, type VersionedPolicy } from '@idp/api-client'
import { Banner, Button, Field, PageHeader, Section, useI18n } from '@idp/ui'
import { computed, reactive } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { ABSOLUTE_MAX_MINUTES, hasStatus, IDLE_MINUTES, POLICY, timeoutsRefused, usePolicy, useVersionedForm } from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import ReadOnlySettings, { type ReadOnlySetting } from '../hub/ReadOnlySettings.vue'
import PolicyReset from './PolicyReset.vue'

const { admin } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const policy = usePolicy()
const form = reactive({ mfaForUsers: true, passkeyRequired: false, idleMinutes: 30, absoluteMinutes: 720 })
const entitlements = useEntitlements()
const editable = useFeature('CUSTOM_POLICY')

function fill(read: VersionedPolicy) {
  form.mfaForUsers = read.policy.mfaForUsers
  form.passkeyRequired = read.policy.passkeyRequired
  form.idleMinutes = read.policy.sessionIdleSeconds / 60
  form.absoluteMinutes = read.policy.sessionAbsoluteSeconds / 60
}

const { version, saved, save, submit, reload } = useVersionedForm(
  policy,
  fill,
  (read) =>
    admin.savePolicy(
      {
        mfaForUsers: form.mfaForUsers,
        passkeyRequired: form.passkeyRequired,
        sessionIdleSeconds: Math.round(form.idleMinutes * 60),
        sessionAbsoluteSeconds: Math.round(form.absoluteMinutes * 60),
      },
      read,
    ),
  () => POLICY,
)

const yesOrNo = (value: boolean) => (value ? t('policy.yes') : t('policy.no'))

/**
 * The policy as saved, for a plan without `CUSTOM_POLICY` or one not read: it stays in effect, and only the reset to the defaults, free
 * on every plan, changes it.
 */
const savedPolicy = computed<ReadOnlySetting[]>(() => {
  const read = policy.data.value?.policy
  if (read === undefined) return []
  return [
    { label: t('policy.mfaForUsers'), value: yesOrNo(read.mfaForUsers) },
    { label: t('policy.passkeyRequired'), value: yesOrNo(read.passkeyRequired) },
    { label: t('policy.idle'), value: String(read.sessionIdleSeconds / 60) },
    { label: t('policy.absolute'), value: String(read.sessionAbsoluteSeconds / 60) },
  ]
})

function resetStarted() {
  saved.value = false
  save.reset()
}
</script>

<template>
  <PageHeader :title="t('nav.policy')" :description="t('policy.description')" />
  <div class="console-stack">
    <ProblemMessage :error="policy.error.value" />
    <p v-if="policy.isPending.value && !policy.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>

    <template v-if="version !== null">
      <form v-if="editable" class="console-stack" data-testid="policy-form" @submit.prevent="submit">
        <Section :title="t('policy.signIn')">
          <div class="policy-checks">
            <label class="policy-check">
              <input v-model="form.mfaForUsers" name="mfa-for-users" type="checkbox" />
              {{ t('policy.mfaForUsers') }}
            </label>
            <p class="console-muted">{{ t('policy.adminsAlways') }}</p>
            <label class="policy-check">
              <input v-model="form.passkeyRequired" name="passkey-required" type="checkbox" />
              {{ t('policy.passkeyRequired') }}
            </label>
          </div>
        </Section>

        <Section :title="t('policy.sessions')" :description="t('policy.sessionsDescription')">
          <div class="console-form policy-timeouts">
            <Field id="idle-minutes" :label="t('policy.idle')" :hint="t('policy.idleHint', { min: IDLE_MINUTES.min, max: IDLE_MINUTES.max })">
              <template #default="{ control }">
                <input
                  v-bind="control"
                  v-model.number="form.idleMinutes"
                  name="idle-minutes"
                  type="number"
                  :min="IDLE_MINUTES.min"
                  :max="IDLE_MINUTES.max"
                  step="any"
                  required
                />
              </template>
            </Field>
            <Field id="absolute-minutes" :label="t('policy.absolute')" :hint="t('policy.absoluteHint', { max: String(ABSOLUTE_MAX_MINUTES) })">
              <template #default="{ control }">
                <input
                  v-bind="control"
                  v-model.number="form.absoluteMinutes"
                  name="absolute-minutes"
                  type="number"
                  :min="IDLE_MINUTES.min"
                  :max="ABSOLUTE_MAX_MINUTES"
                  step="any"
                  required
                />
              </template>
            </Field>
          </div>
        </Section>

        <Banner v-if="hasStatus(save.error.value, PRECONDITION_FAILED)" variant="danger" data-testid="policy-conflict">
          {{ t('policy.conflict') }}
          <template #actions>
            <Button :disabled="policy.isFetching.value" @click="reload">{{ t('policy.loadCurrent') }}</Button>
          </template>
        </Banner>
        <ProblemMessage v-else :error="save.error.value" :rejected="timeoutsRefused(t)" />
        <Banner v-if="saved" variant="success" data-testid="policy-saved">{{ t('policy.saved') }}</Banner>
        <div class="console-actions">
          <Button type="submit" variant="primary" :loading="save.isPending.value">{{ t('policy.save') }}</Button>
        </div>
      </form>

      <Section v-if="editable" anchor="defaults" :title="t('policy.defaults')">
        <PolicyReset :version="version" :fetching="policy.isFetching.value" :reload="reload" @started="resetStarted" />
      </Section>
      <Section v-else anchor="defaults" :title="t('policy.current')">
        <ReadOnlySettings :feature="entitlements.data.value ? 'CUSTOM_POLICY' : null" :settings="savedPolicy">
          <PolicyReset :version="version" :fetching="policy.isFetching.value" :reload="reload" @started="resetStarted" />
        </ReadOnlySettings>
      </Section>
    </template>
  </div>
</template>

<style scoped>
.policy-checks {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.policy-check {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--target-min);
  font-weight: var(--weight-medium);
}

.policy-timeouts {
  max-width: 32rem;
}
</style>
