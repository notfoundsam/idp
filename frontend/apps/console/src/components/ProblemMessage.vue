<script setup lang="ts">
import { needsReauthentication } from '@idp/api-client'
import { Banner, SECTION_ANCHOR, UI_TEXTS, useI18n } from '@idp/ui'
import { computed, inject } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { loginPath } from '../context'
import { CONSOLE_TEXTS } from '../i18n'
import { messageOf } from '../problems'

defineProps<{
  error: unknown
  rejected?: string
  conflict?: string
}>()
const { t } = useI18n(CONSOLE_TEXTS)
const { t: ui } = useI18n(UI_TEXTS)
const route = useRoute()
const router = useRouter()
const anchor = inject(SECTION_ANCHOR, null)

/** Leads back to where the change was refused; the user makes the change again, the page never does it alone. */
const signInAgain = computed(() => {
  const { href } = router.resolve({ path: route.path, query: route.query, hash: anchor === null ? '' : `#${anchor}` })
  return loginPath(href, { reauthenticate: true })
})
</script>

<template>
  <Banner v-if="error" variant="danger">
    {{ messageOf(t, ui, error, rejected, conflict) }}
    <a v-if="needsReauthentication(error)" :href="signInAgain">{{ t('problem.signInAgain') }}</a>
  </Banner>
</template>
