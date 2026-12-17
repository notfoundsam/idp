<script setup lang="ts">
import { UI_TEXTS, useI18n } from './i18n'
import { PASSWORD_MAX_LENGTH, PASSWORD_MIN_LENGTH, PASSWORD_RECOMMENDED_LENGTH } from './password'

const password = defineModel<string>({ required: true })
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <label for="new-password">{{ t('newPassword.label') }}</label>
  <input
    id="new-password"
    v-model="password"
    name="new-password"
    type="password"
    autocomplete="new-password"
    :minlength="PASSWORD_MIN_LENGTH"
    aria-describedby="password-rules"
    required
  />
  <p id="password-rules">
    {{ t('newPassword.rules', { min: PASSWORD_MIN_LENGTH, max: PASSWORD_MAX_LENGTH, recommended: PASSWORD_RECOMMENDED_LENGTH }) }}
  </p>
</template>
