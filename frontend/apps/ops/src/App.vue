<script setup lang="ts">
import { ApiError, type OpsSession } from '@idp/api-client'
import { Banner, Button } from '@idp/ui'
import { onMounted, ref } from 'vue'
import type { Page } from './address'
import type { Ops } from './api'
import EnvironmentBanner from './EnvironmentBanner.vue'
import EnrolPage from './pages/EnrolPage.vue'
import LoginPage from './pages/LoginPage.vue'

const props = defineProps<{ ops: Ops; page: Page; token: string | null }>()

type State = { phase: 'loading' } | { phase: 'signed-out' } | { phase: 'signed-in'; session: OpsSession } | { phase: 'failed' }

const environment = ref<string | null>(null)
const state = ref<State>({ phase: 'loading' })
const leaving = ref(false)

async function loadEnvironment() {
  try {
    environment.value = (await props.ops.client.getEnvironment()).label
  } catch {
    environment.value = null
  }
}

async function loadSession() {
  try {
    state.value = { phase: 'signed-in', session: await props.ops.client.getSession() }
  } catch (error) {
    state.value = error instanceof ApiError && error.status === 401 ? { phase: 'signed-out' } : { phase: 'failed' }
  }
}

/** The session ends on the server whatever the answer, and a session that ended already answers the same. */
async function logOut() {
  leaving.value = true
  try {
    await props.ops.client.logout()
  } catch {
    // A session that ended answers 401, which leaves the operator logged out as well.
  } finally {
    leaving.value = false
    state.value = { phase: 'signed-out' }
  }
}

onMounted(async () => {
  await Promise.all([loadEnvironment(), props.page === 'home' ? loadSession() : Promise.resolve()])
})
</script>

<template>
  <EnvironmentBanner :label="environment" />
  <header class="bar">
    <a class="bar__name" href="/">ops</a>
    <div v-if="page === 'home' && state.phase === 'signed-in'" class="bar__operator">
      <span data-testid="operator">{{ state.session.displayName }}</span>
      <Button variant="secondary" :loading="leaving" data-testid="logout" @click="logOut">Log out</Button>
    </div>
  </header>
  <main class="content">
    <EnrolPage v-if="page === 'enrol'" :ops="ops" :token="token" />
    <template v-else>
      <p v-if="state.phase === 'loading'" class="content__loading">Loading…</p>
      <LoginPage v-else-if="state.phase === 'signed-out'" :ops="ops" @signed-in="state = { phase: 'signed-in', session: $event }" />
      <section v-else-if="state.phase === 'signed-in'" aria-labelledby="home-title" data-testid="home">
        <h1 id="home-title">Signed in as {{ state.session.displayName }}</h1>
      </section>
      <Banner v-else variant="danger" data-testid="session-failed">ops cannot be reached. Reload the page to try again.</Banner>
    </template>
  </main>
</template>

<style scoped>
.bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  min-height: 44px;
  padding: var(--space-2) var(--space-4);
  background: var(--color-text);
  color: var(--color-surface);
}

.bar__name {
  color: var(--color-surface);
  font-family: var(--font-mono);
  font-weight: var(--weight-bold);
  text-decoration: none;
}

.bar__name:hover {
  color: var(--color-surface);
}

.bar__operator {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  min-width: 0;
  overflow-wrap: anywhere;
}

.content {
  padding: var(--space-4);
}

.content__loading {
  color: var(--color-text-muted);
}
</style>
