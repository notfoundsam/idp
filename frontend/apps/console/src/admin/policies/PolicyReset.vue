<script setup lang="ts">
import { PRECONDITION_FAILED } from '@idp/api-client'
import { Banner, Button, ConfirmDialog, useI18n } from '@idp/ui'
import { useMutation } from '@tanstack/vue-query'
import { ref } from 'vue'
import ProblemMessage from '../../components/ProblemMessage.vue'
import { useConsole } from '../../context'
import { CONSOLE_TEXTS } from '../../i18n'
import { hasStatus } from '../admin'

/** Open on every plan, so a policy saved under a former plan can always go back to the defaults. */
const props = defineProps<{ version: string; fetching: boolean; reload: () => Promise<void> }>()
const emit = defineEmits<{ started: [] }>()

const { admin } = useConsole()
const { t } = useI18n(CONSOLE_TEXTS)
const done = ref(false)

const reset = useMutation({
  mutationFn: (read: string) => admin.resetPolicy(read),
  onSuccess: async () => {
    await props.reload()
    done.value = true
  },
})

/** A stale version closes the dialog: the page then offers to load the policy saved meanwhile, which the admin may not want reset. */
async function confirmReset() {
  done.value = false
  emit('started')
  try {
    await reset.mutateAsync(props.version)
  } catch (error) {
    if (!hasStatus(error, PRECONDITION_FAILED)) throw error
  }
}

async function reloadForReset() {
  await props.reload()
  reset.reset()
}
</script>

<template>
  <div class="policy-reset">
    <p class="console-muted">{{ t('policy.defaultsDescription') }}</p>
    <Banner v-if="hasStatus(reset.error.value, PRECONDITION_FAILED)" variant="danger" data-testid="reset-conflict">
      {{ t('policy.resetConflict') }}
      <template #actions>
        <Button :disabled="fetching" @click="reloadForReset">{{ t('policy.loadCurrent') }}</Button>
      </template>
    </Banner>
    <Banner v-if="done" variant="success" data-testid="policy-reset">{{ t('policy.resetDone') }}</Banner>
    <div class="console-actions">
      <ConfirmDialog :title="t('policy.resetTitle')" :confirm-label="t('policy.resetConfirm')" :action="confirmReset" danger>
        <template #trigger>
          <Button>{{ t('policy.reset') }}</Button>
        </template>
        <p>{{ t('policy.resetConsequence') }}</p>
        <template #error="{ error }">
          <ProblemMessage :error="error" />
        </template>
      </ConfirmDialog>
    </div>
  </div>
</template>

<style scoped>
.policy-reset {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}
</style>
