<script setup lang="ts">
import { useId } from 'vue'
import { injectI18n, isLocale, LOCALES, setLocale, translator, UI_TEXTS, type Locale } from '../i18n'

/** Each language is named in itself, so a user who cannot read the page still finds theirs. */
const NAMES: { readonly [L in Locale]: string } = { en: 'English', ru: 'Русский', ja: '日本語' }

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
    <select :id="id" name="language" autocomplete="off" :value="locale" data-testid="language-switcher" @change="picked">
      <option v-for="it in LOCALES" :key="it" :value="it" :lang="it">{{ NAMES[it] }}</option>
    </select>
  </div>
</template>
