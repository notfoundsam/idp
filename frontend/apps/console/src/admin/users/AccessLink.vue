<script setup lang="ts">
import type { AccessLink, UserCard } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, Section, useI18n } from '@idp/ui'
import { computed, nextTick, onMounted, ref, useTemplateRef, watch } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { useChange } from '../../queries'
import { USERS } from '../admin'
import { useLinkHold, type LinkKind } from './access-link'
import AccessLinkDialog from './AccessLinkDialog.vue'

/** [fresh] is a user created just now, whose link is made at once. */
const props = defineProps<{ user: UserCard; fresh: boolean }>()
/** [gone] says that the button which had the focus is no longer there. */
const emit = defineEmits<{ started: []; gone: [] }>()
const { t, d } = useI18n(CONSOLE_TEXTS)
const { admin } = useConsole()

/** Everybody with an email gets the mail instead. */
const kind = computed<LinkKind | null>(() => {
  if (props.user.email !== null) return null
  if (props.user.status === 'INVITED') return 'activation'
  return props.user.status === 'ACTIVE' ? 'reset' : null
})
const label = computed(() => {
  if (kind.value === 'reset') return t('link.makeReset')
  return props.user.linkUntil === null ? t('link.make') : t('link.makeAnother')
})

/** Keeps its kind, since the user may activate the account while the QR code is still on the screen. */
const issued = ref<{ kind: LinkKind; link: AccessLink } | null>(null)
const held = ref(false)
const confirming = ref(false)

const wait = useTemplateRef<{ $el: HTMLElement }>('wait')
const { pending, requesting } = useLinkHold(
  () => issued.value !== null,
  async () => {
    held.value = true
    await nextTick()
    wait.value?.$el.scrollIntoView({ block: 'nearest' })
  },
)

/** Answers nothing, because the cache of the changes would keep the token. */
const issue = useChange(async () => {
  const wanted = kind.value
  if (wanted === null) throw new Error('No link for this user')
  held.value = false
  await requesting(async () => {
    const link = wanted === 'activation' ? (await admin.issueActivationLinks([props.user.id]))[0] : await admin.issueResetLink(props.user.id)
    if (link === undefined) throw new Error('The API answered no link')
    confirming.value = false
    issued.value = { kind: wanted, link }
  })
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
    <Banner v-if="held && pending" ref="wait" data-testid="link-wait">{{ t('link.wait') }}</Banner>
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
    <p v-if="kind === 'activation' && user.linkUntil !== null">
      <RouterLink :to="{ name: 'links', query: { again: null } }">{{ t('links.toHolding') }}</RouterLink>
    </p>
  </Section>
  <AccessLinkDialog v-if="issued" :kind="issued.kind" :link="issued.link" :held="held" @done="close" />
</template>
