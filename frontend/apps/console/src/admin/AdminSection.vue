<script setup lang="ts">
import ProblemMessage from '../components/ProblemMessage.vue'
import { useIsAdmin, useSessions } from '../queries'
import { useEntitlements } from './entitlements'

const sessions = useSessions()
const isAdmin = useIsAdmin()
const entitlements = useEntitlements(isAdmin)
</script>

<template>
  <ProblemMessage :error="sessions.error.value" />
  <p v-if="sessions.isPending.value && !sessions.error.value" role="status">Loading…</p>
  <template v-else-if="isAdmin">
    <p v-if="entitlements.isPending.value && !entitlements.error.value" role="status">Loading…</p>
    <template v-else>
      <div v-if="!entitlements.data.value" data-testid="entitlements-failed">
        <ProblemMessage :error="entitlements.error.value" />
        <p>The pages show only what every plan includes until your plan is read.</p>
        <button type="button" :disabled="entitlements.isFetching.value" @click="entitlements.refetch()">Read the plan again</button>
      </div>
      <RouterView />
    </template>
  </template>
  <p v-else-if="sessions.data.value" data-testid="admins-only">These pages are for the admins of your organisation.</p>
</template>
