<script setup lang="ts">
import { LanguageSwitcher, Logo, useI18n } from '@idp/ui'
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
  <div class="auth">
    <main class="auth-card">
      <header class="auth-card__header">
        <Logo :size="40" />
        <p class="auth-card__host" data-testid="auth-host">{{ host }}</p>
        <h1 class="auth-card__title">{{ title }}</h1>
        <p v-if="identity" class="auth-card__identity">
          <span class="auth-card__identity-label">{{ t('flow.signingInAs') }}</span>
          <span class="auth-card__identity-login" data-testid="flow-login">{{ identity }}</span>
        </p>
      </header>
      <div class="auth-card__body">
        <slot />
      </div>
      <footer class="auth-card__footer">
        <div v-if="$slots.links" class="auth-card__links">
          <slot name="links" />
        </div>
        <LanguageSwitcher />
      </footer>
    </main>
  </div>
</template>

<style scoped>
.auth {
  display: flex;
  justify-content: center;
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--color-surface);
}

.auth-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-6);
  width: 100%;
  min-width: 0;
  padding: var(--space-8) var(--space-4) var(--space-6);
  background: var(--color-surface);
}

.auth-card__header {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}

.auth-card__host {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.auth-card__title {
  font-size: var(--text-xl);
}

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

.auth-card__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.auth-card__footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  margin-top: auto;
  padding-top: var(--space-4);
  border-top: 1px solid var(--color-border);
  font-size: var(--text-sm);
}

.auth-card__footer :deep(.language-switcher) {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-left: auto;
}

.auth-card__footer :deep(.language-switcher select) {
  width: auto;
}

@media (min-width: 640px) {
  .auth {
    align-items: center;
    padding: var(--space-10) var(--space-4);
    background: var(--color-bg);
  }

  .auth-card {
    max-width: 400px;
    padding: var(--space-8);
    border: 1px solid var(--color-border);
    border-radius: var(--radius-lg);
    box-shadow: var(--shadow-lg);
  }

  .auth-card__footer {
    margin-top: 0;
  }
}
</style>

<style>
/* Not scoped: every step and page inside the card lays its form out with these. */
.auth-stack {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.auth-link {
  text-align: center;
}
</style>
