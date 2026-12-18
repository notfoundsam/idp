<script setup lang="ts">
import Field from './components/Field.vue'
import { UI_TEXTS, useI18n } from './i18n'
import { PASSWORD_MAX_LENGTH, PASSWORD_MIN_LENGTH, PASSWORD_RECOMMENDED_LENGTH } from './password'

const password = defineModel<string>({ required: true })
const { t } = useI18n(UI_TEXTS)
</script>

<template>
  <div class="new-password">
    <Field id="new-password" :label="t('newPassword.label')">
      <template #default="{ control }">
        <input
          v-bind="control"
          v-model="password"
          name="new-password"
          type="password"
          autocomplete="new-password"
          :minlength="PASSWORD_MIN_LENGTH"
          aria-describedby="password-rules"
          required
        />
      </template>
    </Field>
    <p id="password-rules" class="new-password__rules">
      {{ t('newPassword.rules', { min: PASSWORD_MIN_LENGTH, max: PASSWORD_MAX_LENGTH, recommended: PASSWORD_RECOMMENDED_LENGTH }) }}
    </p>
  </div>
</template>

<style scoped>
.new-password {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.new-password__rules {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}
</style>
