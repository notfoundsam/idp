<script setup lang="ts">
import type { Notice } from '@idp/api-client'
import { Button, useI18n } from '@idp/ui'
import { nextTick, onMounted, ref, useTemplateRef } from 'vue'
import { LOGIN_TEXTS } from '../i18n'
import type { Login } from '../login'
import { SIGN_IN_METHODS_PATH } from '../pages'

defineProps<{ login: Login }>()
const { t, d } = useI18n(LOGIN_TEXTS)
const step = useTemplateRef<HTMLElement>('step')
const advice = useTemplateRef<HTMLHeadingElement>('advice')
const disowned = ref(false)

function changeOf(kind: Notice['kind']): string {
  switch (kind) {
    case 'PASSKEY_ADDED':
      return t('notices.passkeyAdded')
    case 'TOTP_ADDED':
      return t('notices.totpAdded')
    case 'PASSWORD_RESET':
      return t('notices.passwordReset')
    case 'MFA_RESET':
      return t('notices.mfaReset')
    case 'EMAIL_ADDED':
      return t('notices.emailAdded')
  }
}

/** The button that led here is gone, so a keyboard or a screen reader goes on from the question. */
onMounted(() => step.value?.focus())

async function disown() {
  disowned.value = true
  await nextTick()
  advice.value?.focus()
}
</script>

<template>
  <section ref="step" data-step="NOTICES" class="auth-stack notices-step" tabindex="-1" :aria-label="t('title.notices')">
    <p>{{ t('notices.intro') }}</p>
    <ul class="notices" data-testid="notices">
      <li v-for="notice in login.state.notices" :key="notice.id">
        <span class="notices__kind">{{ changeOf(notice.kind) }}</span>
        <time :datetime="notice.occurredAt" class="notices__time">{{ d(notice.occurredAt) }}</time>
      </li>
    </ul>
    <template v-if="disowned">
      <h2 ref="advice" class="notices__advice" tabindex="-1">{{ t('notices.adviceTitle') }}</h2>
      <ol class="notices__steps">
        <li v-if="login.state.notices.some((it) => it.kind === 'EMAIL_ADDED')">{{ t('notices.adviceEmail') }}</li>
        <li>{{ t('notices.advicePassword') }}</li>
        <li>{{ t('notices.adviceFactors') }}</li>
        <li>{{ t('notices.adviceAdmin') }}</li>
      </ol>
      <Button :href="SIGN_IN_METHODS_PATH" target="_blank" rel="noopener" variant="primary" block>{{ t('notices.openMethods') }}</Button>
      <p class="notices__again">{{ t('notices.again') }}</p>
      <p v-if="login.state.serviceWaits" class="notices__again" data-testid="notices-late">{{ t('notices.late') }}</p>
      <Button block :disabled="login.state.busy" @click="login.passNotices()">{{ t('notices.goOn') }}</Button>
      <Button variant="ghost" block :loading="login.state.busy" @click="login.confirmNotices()">{{ t('notices.confirm') }}</Button>
    </template>
    <template v-else>
      <p>{{ t('notices.question') }}</p>
      <Button variant="primary" block :loading="login.state.busy" @click="login.confirmNotices()">{{ t('notices.confirm') }}</Button>
      <Button block :disabled="login.state.busy" @click="disown">{{ t('notices.disown') }}</Button>
    </template>
  </section>
</template>

<style scoped>
/* It takes the focus only to be read out, so a ring around the whole step would mark nothing to press. */
.notices-step:focus {
  box-shadow: none;
}

.notices {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
}

.notices li {
  display: flex;
  flex-direction: column;
}

.notices__kind {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.notices__time,
.notices__again {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.notices__advice {
  font-size: var(--text-lg);
}

.notices__steps {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding-left: var(--space-5);
  list-style: decimal;
}
</style>
