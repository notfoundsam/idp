<script setup lang="ts">
import AppShell from './AppShell.vue'
import { useConsole } from './context'
import { useLogout } from './logout'
import { useIsAdmin, useSessions } from './queries'

const { browser } = useConsole()
const sessions = useSessions()
const isAdmin = useIsAdmin()
const { logout, busy } = useLogout()
</script>

<template>
  <AppShell :host="browser.host" :email="sessions.data.value?.email ?? null" :admin="isAdmin" :signing-out="busy" @sign-out="logout">
    <RouterView />
  </AppShell>
</template>
