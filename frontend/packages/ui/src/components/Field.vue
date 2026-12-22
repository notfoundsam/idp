<script setup lang="ts">
import { computed, useId } from 'vue'

defineOptions({ inheritAttrs: false })

const props = defineProps<{
  label: string
  hint?: string
  error?: string | null
  id?: string
}>()
const model = defineModel<string>({ default: '' })

const generated = useId()
const id = computed(() => props.id ?? generated)
const hintId = computed(() => `${id.value}-hint`)
const errorId = computed(() => `${id.value}-error`)
const invalid = computed(() => props.error !== undefined && props.error !== null && props.error !== '')
const describedBy = computed(() => {
  const ids = [props.hint ? hintId.value : null, invalid.value ? errorId.value : null].filter((it) => it !== null)
  return ids.length > 0 ? ids.join(' ') : undefined
})
const control = computed(() => ({ id: id.value, 'aria-describedby': describedBy.value, 'aria-invalid': invalid.value ? ('true' as const) : undefined }))
</script>

<template>
  <div class="field" :class="{ 'field--invalid': invalid }">
    <label class="field__label" :for="id">{{ label }}</label>
    <slot :control="control">
      <input v-model="model" v-bind="{ ...$attrs, ...control }" class="field__input" />
    </slot>
    <p v-if="hint" :id="hintId" class="field__hint">{{ hint }}</p>
    <p v-if="invalid" :id="errorId" class="field__error">{{ error }}</p>
  </div>
</template>

<style scoped>
.field {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}

.field__label {
  font-weight: var(--weight-medium);
}

.field__hint {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.field__error {
  color: var(--color-danger);
  font-size: var(--text-sm);
  font-weight: var(--weight-medium);
}
</style>
