<script setup lang="ts">
import type { AccessLink, UserCard } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, Section, useI18n } from '@idp/ui'
import { computed, nextTick, onMounted, ref, useTemplateRef, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, type RouteLocationNormalized } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import { USERS } from '../admin'
import AccessLinkDialog from './AccessLinkDialog.vue'

/** [fresh] is a user created just now, whose link is made at once. */
const props = defineProps<{ user: UserCard; fresh: boolean }>()
/** [gone] says that the button which had the focus is no longer there. */
const emit = defineEmits<{ started: []; gone: [] }>()
const { t, d } = useI18n(CONSOLE_TEXTS)
const { admin } = useConsole()

/** Everybody with an email gets the mail instead. */
const kind = computed(() => {
  if (props.user.email !== null) return null
  if (props.user.status === 'INVITED') return 'activation'
  return props.user.status === 'ACTIVE' ? 'reset' : null
})
const label = computed(() => {
  if (kind.value === 'reset') return t('link.makeReset')
  return props.user.linkUntil === null ? t('link.make') : t('link.makeAnother')
})

/** Keeps its kind, since the user may activate the account while the QR code is still on the screen. */
const issued = ref<{ kind: 'activation' | 'reset'; link: AccessLink } | null>(null)
/** When the request that has no answer yet was sent. */
const askedAt = ref<number | null>(null)
const held = ref(false)
const confirming = ref(false)

/** Answers nothing, because the cache of the changes would keep the token. */
const issue = useChange(async () => {
  const wanted = kind.value
  if (wanted === null) throw new Error('No link for this user')
  held.value = false
  askedAt.value = Date.now()
  try {
    const link = wanted === 'activation' ? (await admin.issueActivationLinks([props.user.id]))[0] : await admin.issueResetLink(props.user.id)
    if (link === undefined) throw new Error('The API answered no link')
    confirming.value = false
    issued.value = { kind: wanted, link }
  } finally {
    askedAt.value = null
  }
}, [USERS])

function start() {
  emit('started')
  issue.mutate(undefined)
}

function confirmed() {
  emit('started')
  return issue.mutateAsync(undefined)
}

onMounted(() => {
  if (props.fresh && kind.value === 'activation' && props.user.linkUntil === null) issue.mutate(undefined)
})

const button = useTemplateRef<{ $el: HTMLElement }>('button')
async function focusButton() {
  await nextTick()
  if (button.value === null) emit('gone')
  else button.value.$el.focus()
}

/** A card that opened for a new user shows its top, so the focus also scrolls to what went wrong. */
watch(issue.isError, (failed) => {
  if (failed && !confirming.value) void focusButton()
})

/** The question goes once the user has an email or is blocked, or once the link it asks about is spent. */
watch(() => kind.value !== null && props.user.linkUntil !== null, (asks) => {
  if (asks || !confirming.value) return
  confirming.value = false
  void focusButton()
})

function close() {
  issued.value = null
  return focusButton()
}

const HOLD_MS = 10_000
let signingOut = false

/**
 * From the request on, since the server ends the link before when it answers, and nobody would see the new one. Only for a while, so an
 * answer that never comes does not lock the page.
 */
const holds = () => !signingOut && (issued.value !== null || (askedAt.value !== null && Date.now() - askedAt.value < HOLD_MS))

const wait = useTemplateRef<{ $el: HTMLElement }>('wait')
async function stay(to: RouteLocationNormalized) {
  // The session is over by then. After a new release the page of the logout loads with a full navigation, which must not ask either.
  if (to.name === 'signed-out') signingOut = true
  if (!holds()) return true
  held.value = true
  await nextTick()
  wait.value?.$el.scrollIntoView({ block: 'nearest' })
  return false
}
onBeforeRouteLeave(stay)
onBeforeRouteUpdate(stay)

const ask = (event: BeforeUnloadEvent) => {
  if (holds()) event.preventDefault()
}
watch(() => askedAt.value !== null || issued.value !== null, (now, _, onCleanup) => {
  if (!now) return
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
    <Banner v-if="held && askedAt !== null" ref="wait" data-testid="link-wait">{{ t('link.wait') }}</Banner>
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
  <AccessLinkDialog v-if="issued" :kind="issued.kind" :link="issued.link" :held="held" @done="close" />
</template>
