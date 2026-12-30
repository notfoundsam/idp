<script setup lang="ts">
import { useI18n } from '@idp/ui'
import { defineAsyncComponent } from 'vue'
import { CONSOLE_TEXTS } from '../i18n'
import { useIsAdmin, useSessions } from '../queries'

/** The first page: an admin comes for the organisation, everybody else for their own account. Each loads only its own. */
const AdminSection = defineAsyncComponent(() => import('../admin/AdminSection.vue'))
const OverviewView = defineAsyncComponent(() => import('../admin/overview/OverviewView.vue'))
const SecurityView = defineAsyncComponent(() => import('./SecurityView.vue'))

const { t } = useI18n(CONSOLE_TEXTS)
/** Fetched once is enough, also with an error: a page that comes and goes with each read anew would ask for one itself, without end. */
const sessions = useSessions()
const isAdmin = useIsAdmin()
</script>

<template>
  <p v-if="!sessions.isFetched.value" role="status" class="console-muted">{{ t('page.loading') }}</p>
  <AdminSection v-else-if="isAdmin"><OverviewView /></AdminSection>
  <SecurityView v-else />
</template>
