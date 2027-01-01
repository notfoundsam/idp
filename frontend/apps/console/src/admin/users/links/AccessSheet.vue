<script setup lang="ts">
import type { AccessLink } from '@idp/api-client'
import { DescriptionList, QrCode, useI18n } from '@idp/ui'
import { computed } from 'vue'
import { useConsole } from '../../../context'
import { CONSOLE_TEXTS } from '../../../i18n'
import { addressOf, holderOf } from '../access-link'

/** What one user is handed, on paper. It speaks to the user, and once cut out it holds nothing of anybody else. */
const props = defineProps<{ link: AccessLink }>()
const { t, d } = useI18n(CONSOLE_TEXTS)
const { browser } = useConsole()

/** Paper knows no time zone, so the time names its own. */
const until = computed(() =>
  d(props.link.expiresAt, { day: 'numeric', month: 'long', year: 'numeric', hour: 'numeric', minute: '2-digit', timeZoneName: 'short' }),
)
</script>

<template>
  <li class="sheet" data-testid="access-sheet">
    <QrCode class="sheet__qr" :value="addressOf(browser.host, 'activation', link)" :label="t('link.qrCode', { user: holderOf(link) })" />
    <div class="sheet__text">
      <h3 class="sheet__name">{{ link.name ?? link.username }}</h3>
      <DescriptionList>
        <div>
          <dt>{{ t('user.username') }}</dt>
          <dd class="sheet__username" data-testid="sheet-username">{{ link.username }}</dd>
        </div>
        <div>
          <dt>{{ t('sheet.address') }}</dt>
          <dd data-testid="sheet-address">https://{{ browser.host }}</dd>
        </div>
        <div>
          <dt>{{ t('sheet.until') }}</dt>
          <dd data-testid="sheet-until">{{ until }}</dd>
        </div>
      </DescriptionList>
      <ol class="sheet__steps">
        <li>{{ t('sheet.scan') }}</li>
        <li>{{ t('sheet.setPassword') }}</li>
        <li>{{ t('sheet.signIn') }}</li>
      </ol>
      <p class="sheet__advice">{{ t('sheet.advice') }}</p>
    </div>
  </li>
</template>

<style scoped>
.sheet {
  display: grid;
  gap: var(--space-4);
  padding: var(--space-4);
  border: 1px dashed var(--color-border-strong);
  background: var(--color-surface);
}

.sheet__qr {
  width: 100%;
  max-width: 14rem;
  height: auto;
}

.sheet__text {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  min-width: 0;
  overflow-wrap: anywhere;
}

.sheet__username {
  font-family: var(--font-mono);
  font-weight: var(--weight-bold);
}

.sheet__steps {
  padding-inline-start: var(--space-5);
}

.sheet__advice {
  font-size: var(--text-sm);
}

@media (min-width: 640px) {
  .sheet {
    grid-template-columns: 14rem minmax(0, 1fr);
  }
}

/* A third of a page, A4 or US Letter, so that a stack is cut in two strokes. Whoever has a long name gets more. */
@media print {
  .sheet {
    grid-template-columns: 52mm minmax(0, 1fr);
    gap: 6mm;
    align-items: center;
    min-height: 84mm;
    padding: 3mm 0;
    border-width: 0 0 1px;
    font-size: 10.5pt;
    line-height: 1.35;
    break-inside: avoid;
  }

  .sheet__qr {
    width: 52mm;
    max-width: none;
  }

  .sheet__advice {
    font-size: 9pt;
  }
}
</style>
