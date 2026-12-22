<script setup lang="ts">
import type { Release } from '@idp/api-client'
import Banner from './components/Banner.vue'
import Button from './components/Button.vue'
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
  <Banner v-if="release.newer" :variant="release.required ? 'warning' : 'info'" data-testid="update-banner">
    <p v-if="release.required">{{ t('problem.outdated') }}</p>
    <p v-else>{{ next === 'page' ? t('update.availableNextPage') : t('update.availableNextStep') }}</p>
    <template v-if="release.required" #actions>
      <Button @click="reloadPage()">{{ t('update.reload') }}</Button>
    </template>
  </Banner>
</template>
