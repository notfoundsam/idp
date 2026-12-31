<script setup lang="ts">
import type { Session } from '@idp/api-client'
import { Badge, Button, ConfirmDialog, DataList, PageHeader, Section, useI18n, type DataColumn, type MenuItem } from '@idp/ui'
import { computed, nextTick, useTemplateRef } from 'vue'
import ProblemMessage from '../components/ProblemMessage.vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { SESSIONS, useChange, useSessions } from '../queries'

const { t, d } = useI18n(CONSOLE_TEXTS)
const { client } = useConsole()
const sessions = useSessions()
const others = computed(() => (sessions.data.value?.sessions ?? []).filter((it) => !it.current).length)

const header = useTemplateRef<InstanceType<typeof PageHeader>>('header')

const endOne = useChange((id: string) => client.endSession(id), [SESSIONS])
const endOthers = useChange(() => client.endOtherSessions(), [SESSIONS])

/** An ended session takes away the control that had the focus, its row or the whole danger zone, so the heading takes the focus. */
const focusPage = () => nextTick(() => header.value?.focus())

/**
 * The sessions are read anew before this resolves. Without other sessions the danger zone is gone with the dialog and its trigger;
 * a session that signed in meanwhile keeps them, and the closing dialog gives the focus back to its trigger.
 */
async function endOtherSessions() {
  await endOthers.mutateAsync(undefined)
  if (others.value === 0) await focusPage()
}

const browserOf = (session: Session) => session.userAgent ?? t('sessions.unknownBrowser')

const columns = computed<DataColumn<Session>[]>(() => [
  { key: 'browser', label: t('sessions.browser') },
  { key: 'address', label: t('sessions.address'), value: (it) => it.ip ?? t('sessions.unknownAddress') },
  { key: 'signedIn', label: t('sessions.signedIn'), nowrap: true, value: (it) => d(it.authenticatedAt) },
  { key: 'lastSeen', label: t('sessions.lastSeen'), nowrap: true, value: (it) => d(it.lastSeenAt) },
])

/** The session of this browser ends only by signing out, from the account menu. */
const actionsOf = (session: Session): MenuItem[] =>
  session.current ? [] : [{ label: t('sessions.end'), danger: true, disabled: endOne.isPending.value, select: () => endOne.mutate(session.id, { onSuccess: focusPage }) }]
</script>

<template>
  <PageHeader ref="header" :title="t('nav.sessions')" :description="t('sessions.description')" />
  <div class="console-stack">
    <ProblemMessage :error="sessions.error.value" />
    <p v-if="sessions.isPending.value && !sessions.error.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
    <template v-if="sessions.data.value">
      <Section>
        <DataList
          :label="t('sessions.list')"
          :columns="columns"
          :rows="sessions.data.value.sessions"
          :row-key="(it) => it.id"
          :row-name="browserOf"
          :actions="actionsOf"
          row-test-id="session"
          :current-row="(it) => it.current"
          :empty-title="t('sessions.none')"
        >
          <template #cell-browser="{ row }">
            <span class="session-browser">
              <Badge v-if="row.current" variant="accent">{{ t('sessions.thisBrowser') }}</Badge>
              <span>{{ browserOf(row) }}</span>
            </span>
          </template>
        </DataList>
        <ProblemMessage :error="endOne.error.value" />
      </Section>
      <Section v-if="others > 0" anchor="danger" :title="t('page.dangerZone')" danger>
        <p class="console-muted">{{ t('sessions.endOthersDescription') }}</p>
        <div class="console-actions">
          <ConfirmDialog
            :title="t('sessions.endOthersTitle')"
            :confirm-label="t('sessions.endOthersConfirm')"
            :action="endOtherSessions"
            danger
          >
            <template #trigger>
              <Button variant="danger">{{ t('sessions.endOthers') }}</Button>
            </template>
            <p>{{ t('sessions.endOthersConsequence', { count: others }) }}</p>
            <template #error="{ error }">
              <ProblemMessage :error="error" />
            </template>
          </ConfirmDialog>
        </div>
      </Section>
    </template>
  </div>
</template>

<style scoped>
.session-browser {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
}
</style>
