<script setup lang="ts">
import { CardPage, LanguageSwitcher, useI18n } from '@idp/ui'
import { LOGIN_TEXTS } from './i18n'

defineProps<{
  host: string
  title: string
  /** The login the flow goes on with, shown on the steps after the first one. */
  identity?: string | null
}>()

const { t } = useI18n(LOGIN_TEXTS)
</script>

<template>
  <CardPage :host="host" :title="title">
    <template v-if="identity" #header>
      <p class="auth-card__identity">
        <span class="auth-card__identity-label">{{ t('flow.signingInAs') }}</span>
        <span class="auth-card__identity-login" data-testid="flow-login">{{ identity }}</span>
      </p>
    </template>
    <slot />
    <template #footer>
      <div v-if="$slots.links" class="auth-card__links">
        <slot name="links" />
      </div>
      <LanguageSwitcher class="auth-card__language" />
    </template>
  </CardPage>
</template>

<style scoped>
.auth-card__identity {
  display: flex;
  flex-direction: column;
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--color-surface-muted);
}

.auth-card__identity-label {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.auth-card__identity-login {
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.auth-card__language {
  margin-left: auto;
}
</style>
