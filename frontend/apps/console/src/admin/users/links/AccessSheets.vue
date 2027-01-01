<script setup lang="ts">
import type { AccessLink } from '@idp/api-client'
import { Banner, Button, Section, useI18n } from '@idp/ui'
import { computed, onBeforeUnmount, onMounted, ref, useTemplateRef } from 'vue'
import { useConsole } from '../../../context'
import { CONSOLE_TEXTS } from '../../../i18n'
import AccessSheet from './AccessSheet.vue'

/** Sheets drawn before the browser gets a turn, so a hundred QR codes do not freeze a phone. */
const DRAWN_AT_ONCE = 2

const props = defineProps<{ links: AccessLink[] }>()
const emit = defineEmits<{ done: [] }>()
const { browser } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)

const drawn = ref(0)
const ready = computed(() => drawn.value >= props.links.length)
/** A browser tells that it prints, and never whether anything came out. So the sheets stay until the admin has looked. */
const printed = ref(false)
const prints = () => {
  if (ready.value) printed.value = true
}

const top = useTemplateRef<HTMLElement>('top')
onMounted(async () => {
  window.addEventListener('beforeprint', prints)
  top.value?.focus()
  while (!ready.value) {
    drawn.value += DRAWN_AT_ONCE
    await new Promise((resolve) => setTimeout(resolve))
  }
})
onBeforeUnmount(() => window.removeEventListener('beforeprint', prints))
</script>

<template>
  <div ref="top" class="sheets-ready console-screen-only" tabindex="-1" role="group" :aria-label="t('links.ready', { count: links.length })">
    <Section :title="t('links.ready', { count: links.length })" :description="t('links.once')">
      <p v-if="!ready" class="console-muted" data-testid="links-drawing">{{ t('links.drawing', { done: drawn, all: links.length }) }}</p>
      <Banner v-if="printed" data-testid="links-check">{{ t('links.check') }}</Banner>
      <p v-else class="console-muted">{{ t('links.cut') }}</p>
      <div class="console-actions">
        <Button v-if="printed" variant="primary" @click="emit('done')">{{ t('links.done') }}</Button>
        <Button :variant="printed ? 'secondary' : 'primary'" :loading="!ready" @click="browser.print()">
          {{ printed ? t('links.printAgain') : t('links.print') }}
        </Button>
      </div>
    </Section>
  </div>

  <ul class="sheets" :aria-label="t('links.sheets')">
    <AccessSheet v-for="link in links.slice(0, drawn)" :key="link.userId" :link="link" />
  </ul>
</template>

<style scoped>
.sheets-ready:focus {
  outline: none;
  box-shadow: none;
}

.sheets {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  padding: 0;
  list-style: none;
}

@media print {
  .sheets {
    display: block;
  }
}
</style>
