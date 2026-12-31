<script setup lang="ts">
import type { Client, RefusedLogin } from '@idp/api-client'
import { Banner, Button, useI18n } from '@idp/ui'
import { computed, onMounted, ref } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import { ADD_EMAIL_PATH, type Refusal } from '../pages'
import { createRecovery } from '../recovery'
import ProblemMessage from '../steps/ProblemMessage.vue'

const props = defineProps<{ client: Client; refusal: Refusal; leave: (url: string) => void }>()

const { t, d } = useI18n(LOGIN_TEXTS)
const loading = ref(true)
const refused = ref<RefusedLogin | null>(null)
const copied = ref<boolean | null>(null)
const signOut = createRecovery()

/** Without a name, such as after the session ended, the page still says what happened and whom to ask. */
onMounted(async () => {
  try {
    if (props.refusal.application !== null) refused.value = await props.client.getRefusedLogin(props.refusal.application)
  } catch {
    refused.value = null
  } finally {
    loading.value = false
  }
})

const explanation = computed(() => {
  const application = refused.value?.application
  if (props.refusal.needsEmail) return application === undefined ? t('noAccess.needsEmailUnnamed') : t('noAccess.needsEmail', { application })
  return application === undefined ? t('noAccess.textUnnamed') : t('noAccess.text', { application })
})

const details = computed(() =>
  [
    { label: t('noAccess.application'), value: refused.value?.application },
    { label: t('noAccess.account'), value: refused.value?.login },
    { label: t('noAccess.time'), value: props.refusal.at === null ? undefined : d(props.refusal.at) },
    { label: t('noAccess.reference'), value: props.refusal.reference ?? undefined },
  ].filter((it): it is { label: string; value: string } => it.value !== undefined),
)

async function copy() {
  const lines = [t(props.refusal.needsEmail ? 'noAccess.requestEmail' : 'noAccess.request'), ...details.value.map((it) => `${it.label}: ${it.value}`)]
  try {
    await window.navigator.clipboard.writeText(lines.join('\n'))
    copied.value = true
  } catch {
    copied.value = false
  }
}

async function switchAccount(url: string) {
  await signOut.send(() => props.client.logout())
  if (signOut.state.done) props.leave(url)
}
</script>

<template>
  <Banner v-if="loading">{{ t('flow.loading') }}</Banner>
  <template v-else>
    <p data-testid="no-access">{{ explanation }}</p>
    <Button v-if="refusal.needsEmail" :href="ADD_EMAIL_PATH" variant="primary" block>{{ t('noAccess.addEmail') }}</Button>
    <template v-if="details.length > 0">
      <dl class="refusal" data-testid="refusal">
        <div v-for="detail in details" :key="detail.label">
          <dt>{{ detail.label }}</dt>
          <dd>{{ detail.value }}</dd>
        </div>
      </dl>
      <Button :variant="refusal.needsEmail ? 'secondary' : 'primary'" block @click="copy">{{ t('noAccess.copy') }}</Button>
      <p role="status" class="refusal__copied">
        <template v-if="copied !== null">{{ copied ? t('noAccess.copied') : t('noAccess.notCopied') }}</template>
      </p>
    </template>
    <template v-if="refused">
      <ProblemMessage :state="signOut.state" />
      <Button block :loading="signOut.state.busy" @click="switchAccount(refused.applicationUrl)">{{ t('noAccess.switch') }}</Button>
      <p class="auth-link">
        <a :href="refused.applicationUrl">{{ t('noAccess.back', { application: refused.application }) }}</a>
      </p>
    </template>
  </template>
</template>

<style scoped>
.refusal {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
}

.refusal dt {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.refusal dd {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.refusal__copied {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.refusal__copied:empty {
  display: none;
}
</style>
