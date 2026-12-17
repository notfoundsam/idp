<script setup lang="ts">
import type { Release } from '@idp/api-client'
import { UI_TEXTS, useI18n } from './i18n'

withDefaults(
  defineProps<{
    release: Release
    reloadPage: () => void
    next?: 'step' | 'page'
  }>(),
  { next: 'step' },
)
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <aside v-if="release.newer" class="update" role="status" data-testid="update-banner">
    <p v-if="release.required">{{ t('problem.outdated') }}</p>
    <p v-else>{{ next === 'page' ? t('update.availableNextPage') : t('update.availableNextStep') }}</p>
    <button v-if="release.required" type="button" @click="reloadPage()">{{ t('update.reload') }}</button>
  </aside>
</template>
