<script setup lang="ts">
import { UI_TEXTS, useI18n } from '../i18n'

withDefaults(defineProps<{ size?: number }>(), { size: 32 })
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <svg class="logo" role="img" :aria-label="t('logo.label')" :width="size" :height="size" viewBox="0 0 32 32" xmlns="http://www.w3.org/2000/svg">
    <rect width="32" height="32" rx="8" fill="#4f46e5" />
    <path d="M16 5.5l8.5 3.2v6.1c0 5.3-3.6 9.9-8.5 11.7-4.9-1.8-8.5-6.4-8.5-11.7V8.7z" fill="#ffffff" />
    <circle cx="16" cy="13.5" r="2.6" fill="#4f46e5" />
    <rect x="14.9" y="14.5" width="2.2" height="6" rx="1.1" fill="#4f46e5" />
  </svg>
</template>
