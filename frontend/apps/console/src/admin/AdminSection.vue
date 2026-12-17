<script setup lang="ts">
import { watch } from 'vue'
import ProblemMessage from '../components/ProblemMessage.vue'
import { useConsole } from '../context'
import { useIsAdmin, useSessions } from '../queries'
import { useAdminStore } from './store'

const { admin } = useConsole()
const store = useAdminStore()
const sessions = useSessions()
const isAdmin = useIsAdmin()

watch(
  isAdmin,
  (yes) => {
    if (yes) void store.loadEntitlements(admin)
  },
  { immediate: true },
)
</script>

<template>
  <ProblemMessage :error="sessions.error.value" />
  <p v-if="sessions.isPending.value && !sessions.error.value" role="status">Loading…</p>
  <template v-else-if="isAdmin">
    <RouterView v-if="store.entitlements" />
    <ProblemMessage v-else-if="store.entitlementsError" :error="store.entitlementsError" />
    <p v-else role="status">Loading…</p>
  </template>
  <p v-else-if="sessions.data.value" data-testid="admins-only">These pages are for the admins of your organisation.</p>
</template>
