<script setup lang="ts">
import { UpdateBanner, useI18n } from '@idp/ui'
import { watchEffect } from 'vue'
import { useConsole } from './context'
import { CONSOLE_TEXTS } from './i18n'

const { release, browser } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)

watchEffect(() => {
  document.title = t('shell.title')
})
</script>

<template>
  <UpdateBanner class="console-screen-only" :release="release" :reload-page="browser.reload" next="page" />
  <RouterView />
</template>
