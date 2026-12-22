<script setup lang="ts">
import { Banner, Button, CardPage, useI18n } from '@idp/ui'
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
  <CardPage :host="browser.host" :title="t('signedOut.title')">
    <section v-if="store.signedOut === 'unconfirmed'" class="signed-out__body" data-testid="signed-out-unconfirmed">
      <Banner variant="danger">{{ t('signedOut.unconfirmed') }}</Banner>
      <Button variant="primary" block :loading="busy" @click="logout">{{ t('signedOut.again') }}</Button>
    </section>
    <Banner v-else variant="success" data-testid="signed-out">{{ t('signedOut.done') }}</Banner>
    <a :href="LOGIN_PATH" class="signed-out__sign-in">{{ t('signedOut.signIn') }}</a>
  </CardPage>
</template>

<style scoped>
.signed-out__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.signed-out__sign-in {
  text-align: center;
}
</style>
