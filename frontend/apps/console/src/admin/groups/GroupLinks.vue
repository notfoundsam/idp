<script setup lang="ts">
import { Button, Field, useI18n } from '@idp/ui'
import { useMutation } from '@tanstack/vue-query'
import { computed, ref } from 'vue'
import type { RouteLocationRaw } from 'vue-router'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../../i18n'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'

interface Linked {
  readonly id: string
  readonly name: string
}

/**
 * The services of a group, or the groups of a service: the same pairs from either side. Adding one gives access, so it needs the plan.
 * Taking one away does not.
 */
const props = defineProps<{
  items: readonly Linked[]
  options: readonly Linked[]
  pickLabel: string
  addLabel: string
  empty: string
  to: (id: string) => RouteLocationRaw
  add: (id: string) => Promise<unknown>
  remove: (id: string) => Promise<unknown>
}>()
const { t } = useI18n(CONSOLE_TEXTS)
const entitlements = useEntitlements()
const extendable = useFeature('GROUPS')

const picked = ref('')
const free = computed(() => props.options.filter((option) => !props.items.some((it) => it.id === option.id)))
const adding = useMutation({
  mutationFn: (id: string) => props.add(id),
  onSuccess: () => {
    picked.value = ''
  },
})
const removing = useMutation({ mutationFn: (id: string) => props.remove(id) })
</script>

<template>
  <ul v-if="items.length > 0" class="links">
    <li v-for="item in items" :key="item.id" class="links__item" data-testid="linked">
      <RouterLink :to="to(item.id)" class="links__name">{{ item.name }}</RouterLink>
      <Button
        :aria-label="t('group.unlinkNamed', { name: item.name })"
        :loading="removing.isPending.value && removing.variables.value === item.id"
        @click="removing.mutate(item.id)"
      >
        {{ t('group.unlink') }}
      </Button>
    </li>
  </ul>
  <p v-else class="console-muted" data-testid="no-links">{{ empty }}</p>
  <ProblemMessage :error="removing.error.value" />
  <form v-if="extendable && free.length > 0" class="console-form links__form" data-testid="link-form" @submit.prevent="adding.mutate(picked)">
    <Field id="link-pick" :label="pickLabel">
      <template #default="{ control }">
        <select v-bind="control" v-model="picked" name="link-pick" required>
          <option value="" disabled></option>
          <option v-for="option in free" :key="option.id" :value="option.id">{{ option.name }}</option>
        </select>
      </template>
    </Field>
    <ProblemMessage :error="adding.error.value" />
    <div class="console-actions">
      <Button type="submit" :loading="adding.isPending.value">{{ addLabel }}</Button>
    </div>
  </form>
  <div v-else-if="entitlements.data.value && !extendable" class="console-actions">
    <HubAction :label="addLabel" reason="GROUPS" />
  </div>
</template>

<style scoped>
.links {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: 0;
  list-style: none;
}

.links__item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2) var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
}

.links__name {
  min-width: 0;
  overflow-wrap: anywhere;
}

.links__form {
  max-width: 32rem;
}
</style>
