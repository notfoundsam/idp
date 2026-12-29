<script setup lang="ts">
import { Banner, Button, Field, useI18n } from '@idp/ui'
import { useMutation, useQueryClient } from '@tanstack/vue-query'
import { computed, ref } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { GROUPS, hasStatus, MAX_USERS_PER_CALL, SERVICE_PROVIDERS, useGroups, USERS, useServiceProviders } from '../admin'
import { useEntitlements, useFeature } from '../entitlements'
import HubAction from '../hub/HubAction.vue'

/** Lets the [selected] users into a service or adds them to a group, all at once. */
const props = defineProps<{ selected: readonly string[] }>()
const emit = defineEmits<{ given: [] }>()
const { t } = useI18n(CONSOLE_TEXTS)
const { admin } = useConsole()
const queries = useQueryClient()
const entitlements = useEntitlements()
const assigns = useFeature('CONSOLE_USERS')
const joins = useFeature('GROUPS')
const services = useServiceProviders()
const groups = useGroups()

interface Target {
  readonly kind: 'service' | 'group'
  readonly id: string
  readonly name: string
}

const toServices = computed<Target[]>(() => (assigns.value ? (services.data.value ?? []).map(({ id, name }) => ({ kind: 'service', id, name })) : []))
/** The directory alone decides who is in a group it manages. */
const toGroups = computed<Target[]>(() =>
  joins.value ? (groups.data.value ?? []).filter((it) => !it.managed).map(({ id, name }) => ({ kind: 'group', id, name })) : [],
)
const picked = ref('')
const target = computed(() => [...toServices.value, ...toGroups.value].find((it) => `${it.kind}:${it.id}` === picked.value))
const given = ref<{ target: Target; count: number } | null>(null)

const giving = useMutation({
  mutationFn: async ({ target, users }: { target: Target; users: readonly string[] }) => {
    for (let from = 0; from < users.length; from += MAX_USERS_PER_CALL) {
      const some = users.slice(from, from + MAX_USERS_PER_CALL)
      await (target.kind === 'service' ? admin.assignUsers(target.id, some) : admin.addGroupMembers(target.id, some))
    }
  },
  onSuccess: async (_, { target, users }) => {
    given.value = { target, count: users.length }
    picked.value = ''
    emit('given')
    await Promise.all([USERS, GROUPS, SERVICE_PROVIDERS].map((queryKey) => queries.invalidateQueries({ queryKey })))
  },
})

function give() {
  if (target.value === undefined || props.selected.length === 0) return
  given.value = null
  giving.mutate({ target: target.value, users: [...props.selected] })
}
</script>

<template>
  <Banner v-if="given" variant="success" data-testid="given">
    {{ t(given.target.kind === 'service' ? 'users.gaveService' : 'users.gaveGroup', { count: given.count, name: given.target.name }) }}
  </Banner>
  <Banner v-if="hasStatus(giving.error.value, 404)" variant="danger">{{ t('refused.userGone') }}</Banner>
  <ProblemMessage v-else :error="giving.error.value" />
  <form v-if="toServices.length + toGroups.length > 0" class="give-access" data-testid="give-form" @submit.prevent="give">
    <Field id="give-target" :label="t('users.give')">
      <template #default="{ control }">
        <select v-bind="control" v-model="picked" required>
          <option value="" disabled>{{ t('users.givePick') }}</option>
          <optgroup v-if="toServices.length > 0" :label="t('nav.serviceProviders')">
            <option v-for="option in toServices" :key="option.id" :value="`service:${option.id}`">{{ option.name }}</option>
          </optgroup>
          <optgroup v-if="toGroups.length > 0" :label="t('nav.groups')">
            <option v-for="option in toGroups" :key="option.id" :value="`group:${option.id}`">{{ option.name }}</option>
          </optgroup>
        </select>
      </template>
    </Field>
    <Button type="submit" variant="primary" :loading="giving.isPending.value" :disabled="selected.length === 0">
      {{ t('users.giveSelected', { count: selected.length }) }}
    </Button>
  </form>
  <div v-else-if="entitlements.data.value && !assigns && !joins" class="console-actions give-access">
    <HubAction :label="t('users.give')" reason="CONSOLE_USERS" />
  </div>
</template>

<style scoped>
.give-access {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: var(--space-3) var(--space-4);
  margin-bottom: var(--space-4);
}
</style>
