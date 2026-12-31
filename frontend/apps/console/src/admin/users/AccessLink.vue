<script setup lang="ts">
import type { AccessLink, UserCard } from '@idp/api-client'
import { Button, ConfirmDialog, Section, useI18n } from '@idp/ui'
import { computed, nextTick, onMounted, ref, useTemplateRef, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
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
const waiting = ref(false)
const held = ref(false)
const confirming = ref(false)

/** Answers nothing, because the cache of the changes would keep the token. */
const issue = useChange(async () => {
  const wanted = kind.value
  if (wanted === null) throw new Error('No link for this user')
  held.value = false
  waiting.value = true
  try {
    const link = wanted === 'activation' ? (await admin.issueActivationLinks([props.user.id]))[0] : await admin.issueResetLink(props.user.id)
    if (link === undefined) throw new Error('The API answered no link')
    confirming.value = false
    issued.value = { kind: wanted, link }
  } finally {
    waiting.value = false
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

/** The section goes with its question once the user has an email or is blocked. */
watch(kind, (now) => {
  if (now !== null || !confirming.value) return
  confirming.value = false
  void focusButton()
})

function close() {
  issued.value = null
  return focusButton()
}

/** From the request on, since the server ends the link before when it answers, and nobody would see the new one. */
const holding = computed(() => waiting.value || issued.value !== null)
function stay() {
  held.value = holding.value
  return !holding.value
}
onBeforeRouteLeave(stay)
onBeforeRouteUpdate(stay)

const ask = (event: BeforeUnloadEvent) => event.preventDefault()
watch(holding, (now, _, onCleanup) => {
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
