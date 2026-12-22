<script setup lang="ts">
import Logo from './Logo.vue'

/** A page that is one card, such as a step of signing in: the logo, the host and the title, then the content and a footer. */
defineProps<{ host: string; title: string }>()
defineSlots<{
  /** More of the header, below the title. */
  header?: () => unknown
  default?: () => unknown
  footer?: () => unknown
}>()
</script>

<template>
  <div class="card-page">
    <main class="card-page__card">
      <header class="card-page__header">
        <Logo :size="40" />
        <p class="card-page__host" data-testid="auth-host">{{ host }}</p>
        <h1 class="card-page__title">{{ title }}</h1>
        <slot name="header" />
      </header>
      <div class="card-page__body">
        <slot />
      </div>
      <footer v-if="$slots.footer" class="card-page__footer">
        <slot name="footer" />
      </footer>
    </main>
  </div>
</template>

<style scoped>
.card-page {
  display: flex;
  justify-content: center;
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--color-surface);
}

.card-page__card {
  display: flex;
  flex-direction: column;
  gap: var(--space-6);
  width: 100%;
  min-width: 0;
  padding: var(--space-8) var(--space-4) var(--space-6);
  background: var(--color-surface);
}

.card-page__header {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}

.card-page__host {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
  overflow-wrap: anywhere;
}

.card-page__title {
  font-size: var(--text-xl);
}

.card-page__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.card-page__footer {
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

@media (min-width: 640px) {
  .card-page {
    align-items: center;
    padding: var(--space-10) var(--space-4);
    background: var(--color-bg);
  }

  .card-page__card {
    max-width: 400px;
    padding: var(--space-8);
    border: 1px solid var(--color-border);
    border-radius: var(--radius-lg);
    box-shadow: var(--shadow-lg);
  }

  .card-page__footer {
    margin-top: 0;
  }
}
</style>
