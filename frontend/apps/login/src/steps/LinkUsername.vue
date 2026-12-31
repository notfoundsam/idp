<script setup lang="ts">
import { Field, useI18n } from '@idp/ui'
import { LOGIN_TEXTS } from '../i18n'

defineProps<{ username: string | null }>()

const { t } = useI18n(LOGIN_TEXTS)
</script>

<template>
  <!-- A field on the screen, because not every password manager reads a hidden one, and the password would be saved without its login. -->
  <Field
    v-if="username !== null"
    id="username"
    :model-value="username"
    :label="t('username.label')"
    name="username"
    type="text"
    autocomplete="username"
    readonly
  />
</template>
