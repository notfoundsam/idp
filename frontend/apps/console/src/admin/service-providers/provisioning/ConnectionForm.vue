<script setup lang="ts">
import type { ProvisioningConnection } from '@idp/api-client'
import { Button, Field, useI18n } from '@idp/ui'
import { ref } from 'vue'
import ProblemMessage from '../../../components/ProblemMessage.vue'
import { CONSOLE_TEXTS } from '../../../i18n'

const props = defineProps<{ url: string; error: unknown; pending: boolean }>()
const emit = defineEmits<{ save: [connection: ProvisioningConnection] }>()
const { t } = useI18n(CONSOLE_TEXTS)

const url = ref(props.url)
/** Never filled in: the API gives no token back, and another address needs it again. */
const token = ref('')
</script>

<template>
  <form class="console-form" data-testid="connection-form" @submit.prevent="emit('save', { url: url.trim(), token: token.trim() })">
    <Field id="scim-url" v-model="url" :label="t('provisioning.url')" :hint="t('provisioning.urlHint')" name="scim-url" type="url" maxlength="2048" autocomplete="off" required />
    <Field id="scim-token" v-model="token" :label="t('provisioning.token')" :hint="t('provisioning.tokenHint')" name="scim-token" type="password" maxlength="4096" autocomplete="off" required />
    <ProblemMessage :error="error" :rejected="t('refused.provisioning')" />
    <div class="console-actions">
      <Button type="submit" variant="primary" :loading="pending">{{ t('provisioning.connect') }}</Button>
    </div>
  </form>
</template>
