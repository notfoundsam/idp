<script setup lang="ts">
import { PRECONDITION_FAILED, type VersionedPolicy } from '@idp/api-client'
import { Banner, useI18n } from '@idp/ui'
import { useMutation } from '@tanstack/vue-query'
import { reactive, ref } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { ABSOLUTE_MAX_MINUTES, hasStatus, IDLE_MINUTES, POLICY, timeoutsRefused, usePolicy, useVersionedForm } from '../admin'
import ConfirmAction from '../ConfirmAction.vue'
import { useFeature } from '../entitlements'

const { admin } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const policy = usePolicy()
const form = reactive({ mfaForUsers: true, passkeyRequired: false, idleMinutes: 30, absoluteMinutes: 720 })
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

const resetDone = ref(false)
/** Open on every plan, so a policy saved under a former plan can always go back to the defaults. */
const reset = useMutation({
  mutationFn: (read: string) => admin.resetPolicy(read),
  onSuccess: async () => {
    await reload()
    saved.value = false
    resetDone.value = true
  },
})

function resetPolicy() {
  saved.value = false
  resetDone.value = false
  save.reset()
  if (version.value !== null) reset.mutate(version.value)
}

async function reloadForReset() {
  await reload()
  reset.reset()
}
</script>

<template>
  <h1>Policy</h1>
  <ProblemMessage :error="policy.error.value" />
  <p v-if="policy.isPending.value && !policy.error.value" role="status">Loading…</p>
  <Banner v-if="!editable" variant="hub" :title="t('hub.available')" data-testid="hub-banner">
    {{ t('hub.feature.CUSTOM_POLICY') }} {{ t('hub.notIncluded') }} {{ t('hub.note.policy') }}
  </Banner>
  <form v-if="version !== null" data-testid="policy-form" @submit.prevent="submit">
    <fieldset :disabled="!editable">
      <legend>Sign-in</legend>
      <label>
        <input v-model="form.mfaForUsers" name="mfa-for-users" type="checkbox" />
        Users sign in with a second factor
      </label>
      <p>Admins always sign in with a second factor, so the policy has no switch for them.</p>
      <label>
        <input v-model="form.passkeyRequired" name="passkey-required" type="checkbox" />
        Everyone signs in with a passkey
      </label>
    </fieldset>
    <fieldset :disabled="!editable">
      <legend>Sessions</legend>
      <label for="idle-minutes">Idle timeout, minutes</label>
      <input id="idle-minutes" v-model.number="form.idleMinutes" name="idle-minutes" type="number" :min="IDLE_MINUTES.min" :max="IDLE_MINUTES.max" step="any" required />
      <label for="absolute-minutes">Session lifetime, minutes</label>
      <input
        id="absolute-minutes"
        v-model.number="form.absoluteMinutes"
        name="absolute-minutes"
        type="number"
        :min="IDLE_MINUTES.min"
        :max="ABSOLUTE_MAX_MINUTES"
        step="any"
        required
      />
      <p>A shorter timeout reaches the sessions already open on their next request.</p>
    </fieldset>
    <template v-if="editable">
      <div v-if="hasStatus(save.error.value, PRECONDITION_FAILED)" role="alert" data-testid="policy-conflict">
        <p>Someone else saved the policy after you opened it. Load their version, then make your change again.</p>
        <button type="button" :disabled="policy.isFetching.value" @click="reload">Load the current policy</button>
      </div>
      <ProblemMessage v-else :error="save.error.value" :rejected="timeoutsRefused(t)" />
      <p v-if="saved" role="status" data-testid="policy-saved">The policy is saved.</p>
      <button type="submit" :disabled="save.isPending.value">Save policy</button>
    </template>
  </form>

  <section v-if="version !== null" aria-labelledby="defaults-heading">
    <h2 id="defaults-heading">Defaults</h2>
    <p>The defaults of a new organisation: users sign in with a second factor, the idle timeout is 30 minutes and a session lasts 12 hours.</p>
    <div v-if="hasStatus(reset.error.value, PRECONDITION_FAILED)" role="alert" data-testid="reset-conflict">
      <p>Someone else saved the policy after you opened it. Load their version, then reset it if you still want to.</p>
      <button type="button" :disabled="policy.isFetching.value" @click="reloadForReset">Load the current policy</button>
    </div>
    <ProblemMessage v-else :error="reset.error.value" />
    <p v-if="resetDone" role="status" data-testid="policy-reset">The policy is back at the defaults.</p>
    <ConfirmAction
      label="Reset to the defaults"
      question="Replace the policy with the defaults of a new organisation?"
      confirm="Reset the policy"
      :busy="reset.isPending.value"
      @confirmed="resetPolicy"
    />
  </section>
</template>
