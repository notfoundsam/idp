<script setup lang="ts">
import { Button, useI18n } from '@idp/ui'
import { LOGIN_TEXTS } from '../i18n'
import { LOGIN_PATH } from '../pages'

defineProps<{ reference: string | null }>()

const { t } = useI18n(LOGIN_TEXTS)
</script>

<template>
  <p>{{ t('failed.text') }}</p>
  <p v-if="reference">
    {{ t('failed.again') }} <strong class="auth-reference" data-testid="reference">{{ reference }}</strong>
  </p>
  <Button :href="LOGIN_PATH" variant="primary" block>{{ t('failed.account') }}</Button>
</template>
