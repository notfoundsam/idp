<script setup lang="ts">
import type { Factors } from '@idp/api-client'
import { Button, registerPasskey, Section, useI18n } from '@idp/ui'
import { KeyRound } from '@lucide/vue'
import { useConsole } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { FACTORS, useChange } from '../queries'
import { useAccountStore } from '../store'
import EndSessionsOffer from './EndSessionsOffer.vue'
import ProblemMessage from './ProblemMessage.vue'

const props = defineProps<{
  factors: Factors
  login: string | null
}>()

const { t, d } = useI18n(CONSOLE_TEXTS)
const { client, browser } = useConsole()
const store = useAccountStore()

/** The options name no user, so the passkey is labelled with their login, or with the host. */
const add = useChange(
  async (credentials: CredentialsContainer) => {
    const options = await client.beginPasskey()
    return client.addPasskey(await registerPasskey(credentials, options, props.login ?? browser.host))
  },
  [FACTORS],
  (result) => store.factorChanged('passkeys', result.recoveryCodes),
)
const remove = useChange((id: string) => client.removePasskey(id), [FACTORS], () => store.factorChanged('passkeys'))
</script>

<template>
  <Section anchor="passkeys" :title="t('passkeys.title')" :description="t('passkeys.description')">
    <ul v-if="factors.passkeys.length > 0" class="passkeys" :aria-label="t('passkeys.list')">
      <li v-for="passkey in factors.passkeys" :key="passkey.id" class="passkeys__item" data-testid="passkey">
        <KeyRound class="passkeys__icon" :size="20" aria-hidden="true" />
        <div class="passkeys__details">
          <span class="passkeys__added">{{ t('passkeys.added', { date: d(passkey.createdAt) }) }}</span>
          <span class="passkeys__meta">
            <span>{{ passkey.lastUsedAt ? t('passkeys.lastUsed', { date: d(passkey.lastUsedAt) }) : t('passkeys.neverUsed') }}</span>
            <span aria-hidden="true"> · </span>
            <span>{{ passkey.backedUp ? t('passkeys.synced') : t('passkeys.oneDevice') }}</span>
          </span>
        </div>
        <Button
          :disabled="remove.isPending.value"
          :aria-label="t('passkeys.removeLabel', { date: d(passkey.createdAt) })"
          @click="remove.mutate(passkey.id)"
        >
          {{ t('passkeys.remove') }}
        </Button>
      </li>
    </ul>
    <p v-else class="console-muted" data-testid="no-passkeys">{{ t('passkeys.none') }}</p>
    <ProblemMessage :error="remove.error.value" :rejected="t('problem.factorRequired')" />
    <ProblemMessage :error="add.error.value" />
    <div v-if="browser.credentials" class="console-actions">
      <Button variant="primary" :loading="add.isPending.value" @click="add.mutate(browser.credentials)">{{ t('passkeys.add') }}</Button>
    </div>
    <p v-else class="console-muted">{{ t('passkeys.unsupported') }}</p>
    <EndSessionsOffer factor="passkeys" />
  </Section>
</template>

<style scoped>
.passkeys {
  display: flex;
  flex-direction: column;
  padding: 0;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  list-style: none;
}

.passkeys__item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
}

.passkeys__item + .passkeys__item {
  border-top: 1px solid var(--color-border);
}

.passkeys__icon {
  flex: none;
  color: var(--color-text-muted);
}

.passkeys__details {
  display: flex;
  flex: 1 1 12rem;
  flex-direction: column;
  min-width: 0;
}

.passkeys__added {
  font-weight: var(--weight-medium);
}

.passkeys__meta {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}
</style>
