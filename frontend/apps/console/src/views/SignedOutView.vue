<script setup lang="ts">
import { Banner, Button, Logo, useI18n } from '@idp/ui'
import { LOGIN_PATH, useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { useLogout } from '../logout'
import { useAccountStore } from '../store'

const { t } = useI18n(CONSOLE_TEXTS)
const { browser } = useConsole()
const store = useAccountStore()
const { logout, busy } = useLogout()
</script>

<template>
  <div class="signed-out">
    <main class="signed-out__card">
      <header class="signed-out__header">
        <Logo :size="40" />
        <p class="signed-out__host">{{ browser.host }}</p>
        <h1>{{ t('signedOut.title') }}</h1>
      </header>
      <section v-if="store.signedOut === 'unconfirmed'" class="signed-out__body" data-testid="signed-out-unconfirmed">
        <Banner variant="danger">{{ t('signedOut.unconfirmed') }}</Banner>
        <Button variant="primary" block :loading="busy" @click="logout">{{ t('signedOut.again') }}</Button>
      </section>
      <Banner v-else variant="success" data-testid="signed-out">{{ t('signedOut.done') }}</Banner>
      <a :href="LOGIN_PATH" class="signed-out__sign-in">{{ t('signedOut.signIn') }}</a>
    </main>
  </div>
</template>

<style scoped>
.signed-out {
  display: flex;
  justify-content: center;
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--color-surface);
}

.signed-out__card {
  display: flex;
  flex-direction: column;
  gap: var(--space-6);
  width: 100%;
  padding: var(--space-8) var(--space-4) var(--space-6);
  background: var(--color-surface);
}

.signed-out__header {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}

.signed-out__host {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.signed-out__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.signed-out__sign-in {
  text-align: center;
}


@media (min-width: 640px) {
  .signed-out {
    align-items: center;
    padding: var(--space-10) var(--space-4);
    background: var(--color-bg);
  }

  .signed-out__card {
    max-width: 400px;
    padding: var(--space-8);
    border: 1px solid var(--color-border);
    border-radius: var(--radius-lg);
    box-shadow: var(--shadow-lg);
  }
}
</style>
