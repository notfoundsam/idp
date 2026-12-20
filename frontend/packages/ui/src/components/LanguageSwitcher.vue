<script setup lang="ts">
import { useId } from 'vue'
import { injectI18n, isLocale, LANGUAGE_NAMES, LOCALES, setLocale, translator, UI_TEXTS } from '../i18n'

const i18n = injectI18n()
const { t, locale } = translator(i18n, UI_TEXTS)
const id = useId()

function picked(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  if (isLocale(value)) setLocale(i18n, value)
}
</script>

<template>
  <div class="language-switcher">
    <label :for="id">{{ t('language.label') }}</label>
    <select :id="id" class="language-switcher__select" name="language" autocomplete="off" :value="locale" data-testid="language-switcher" @change="picked">
      <option v-for="it in LOCALES" :key="it" :value="it" :lang="it">{{ LANGUAGE_NAMES[it] }}</option>
    </select>
  </div>
</template>

<style scoped>
.language-switcher {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.language-switcher__select {
  width: auto;
}
</style>
