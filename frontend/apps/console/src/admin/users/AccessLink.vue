<script setup lang="ts">
import type { AccessLink, UserCard } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, Dialog, QrCode, Section, useI18n } from '@idp/ui'
import { computed, nextTick, onMounted, ref, useTemplateRef, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import { USERS } from '../admin'
import { useAdminStore } from '../store'

type Kind = 'activation' | 'reset'

const props = defineProps<{ user: UserCard }>()
const emit = defineEmits<{ started: [] }>()
const { t, d } = useI18n(CONSOLE_TEXTS)
const { admin, browser } = useConsole()
const store = useAdminStore()

/** Everybody with an email gets the mail instead. */
const kind = computed<Kind | null>(() => {
  if (props.user.email !== null) return null
  if (props.user.status === 'INVITED') return 'activation'
  return props.user.status === 'ACTIVE' ? 'reset' : null
})
const label = computed(() => {
  if (kind.value === 'reset') return t('link.makeReset')
  return props.user.linkUntil === null ? t('link.make') : t('link.makeAnother')
})

/** Keeps its kind, since the user may activate the account while the QR code is still on the screen. */
const issued = ref<{ kind: Kind; link: AccessLink } | null>(null)
const recipient = computed(() => {
  const { name, username } = issued.value?.link ?? { name: null, username: '' }
  return name === null ? username : `${name} (${username})`
})
const address = computed(() => {
  if (issued.value === null) return ''
  const { token, username } = issued.value.link
  const page = issued.value.kind === 'activation' ? 'invite' : 'reset-password'
  return `https://${browser.host}/${page}#${new URLSearchParams({ token, login: username }).toString()}`
})

const confirming = ref(false)
const copied = ref<boolean | null>(null)
const held = ref(false)

/** Answers nothing, because the cache of the changes would keep the token. */
const issue = useChange(
  async (wanted: Kind) => {
    const link = wanted === 'activation' ? (await admin.issueActivationLinks([props.user.id]))[0] : await admin.issueResetLink(props.user.id)
    if (link === undefined) throw new Error('The API answered no link')
    copied.value = null
    held.value = false
    confirming.value = false
    issued.value = { kind: wanted, link }
  },
  [USERS],
)

function start() {
  emit('started')
  if (kind.value !== null) issue.mutate(kind.value)
}

function confirmed() {
  emit('started')
  return kind.value === null ? Promise.resolve() : issue.mutateAsync(kind.value)
}

const button = useTemplateRef<{ $el: HTMLElement }>('button')
async function focusButton() {
  await nextTick()
  button.value?.$el.focus()
}

/** A card that opened for a new user shows its top, so the focus also scrolls to what went wrong. */
watch(
  issue.isError,
  (failed) => {
    if (failed && !confirming.value) button.value?.$el.focus()
  },
  { flush: 'post' },
)

onMounted(() => {
  if (store.takeHandOver(props.user.id) && kind.value !== null) issue.mutate(kind.value)
})

async function copy() {
  try {
    await window.navigator.clipboard.writeText(address.value)
    copied.value = true
  } catch {
    copied.value = false
  }
}

function close() {
  issued.value = null
  return focusButton()
}

function stay() {
  held.value = issued.value !== null
  return issued.value === null
}
onBeforeRouteLeave(stay)
onBeforeRouteUpdate(stay)

const ask = (event: BeforeUnloadEvent) => event.preventDefault()
watch(issued, (shown, _, onCleanup) => {
  if (shown === null) return
  window.addEventListener('beforeunload', ask)
  onCleanup(() => window.removeEventListener('beforeunload', ask))
})
</script>

<template>
  <Section
    v-if="kind"
    anchor="access-link"
    :title="kind === 'activation' ? t('link.activation') : t('link.reset')"
    :description="kind === 'activation' ? t('link.activationDescription') : t('link.resetDescription')"
  >
    <p v-if="user.linkUntil !== null" class="console-muted" data-testid="link-until">{{ t('link.until', { date: d(user.linkUntil) }) }}</p>
    <ProblemMessage v-if="!confirming" :error="issue.error.value" :rejected="t('refused.link')" />
    <div class="console-actions">
      <ConfirmDialog
        v-if="user.linkUntil !== null"
        v-model:open="confirming"
        :title="t('link.againTitle', { login: user.username ?? '' })"
        :confirm-label="t('link.againConfirm')"
        :action="confirmed"
      >
        <template #trigger>
          <Button ref="button">{{ label }}</Button>
        </template>
        <p>{{ t('link.againConsequence') }}</p>
        <template #error="{ error }">
          <ProblemMessage :error="error" :rejected="t('refused.link')" />
        </template>
      </ConfirmDialog>
      <Button v-else ref="button" :loading="issue.isPending.value" @click="start">{{ label }}</Button>
    </div>
  </Section>
  <Dialog :open="issued !== null" :title="t('link.title', { user: recipient })" persistent>
    <template v-if="issued">
      <p>{{ issued.kind === 'activation' ? t('link.scanActivation') : t('link.scanReset') }}</p>
      <QrCode class="access-link__qr" :value="address" :label="t('link.qrCode', { user: recipient })" />
      <p data-testid="link-expires">{{ t('link.expires', { date: d(issued.link.expiresAt) }) }}</p>
      <div class="access-link__copy">
        <Button @click="copy">{{ t('link.copy') }}</Button>
        <p role="status" class="access-link__result">
          <template v-if="copied !== null">{{ copied ? t('link.copied') : t('link.notCopied') }}</template>
        </p>
      </div>
      <code v-if="copied === false" class="access-link__address" data-testid="link-address">{{ address }}</code>
      <Banner v-if="held" variant="warning" data-testid="link-held">{{ t('link.once') }}</Banner>
      <p v-else class="console-muted">{{ t('link.once') }}</p>
    </template>
    <template #actions>
      <Button variant="primary" @click="close">{{ t('link.done') }}</Button>
    </template>
  </Dialog>
</template>

<style scoped>
.access-link__qr {
  align-self: center;
  width: 100%;
  max-width: 16rem;
  height: auto;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.access-link__copy {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2) var(--space-3);
}

.access-link__result {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.access-link__address {
  font-size: var(--text-sm);
  overflow-wrap: anywhere;
}
</style>
