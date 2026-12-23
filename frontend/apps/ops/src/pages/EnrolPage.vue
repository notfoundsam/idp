<script setup lang="ts">
import { Banner, Button, Field } from '@idp/ui'
import { ref } from 'vue'
import { problemOf, type Ops } from '../api'
import PasskeysUnsupportedBanner from '../components/PasskeysUnsupportedBanner.vue'

const props = defineProps<{ ops: Ops; token: string | null }>()

const label = ref('')
const busy = ref(false)
const enrolled = ref(false)
const problem = ref<string | null>(null)

async function enrol() {
  if (props.token === null) return
  busy.value = true
  problem.value = null
  try {
    await props.ops.enrol(props.token, label.value)
    enrolled.value = true
  } catch (error) {
    problem.value = problemOf(error, 'enrol')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="card" aria-labelledby="enrol-title">
    <h1 id="enrol-title">Enrol a passkey</h1>
    <Banner v-if="token === null" variant="danger" data-testid="enrol-broken-link">
      This link is incomplete. Open the whole link from the mail again.
    </Banner>
    <template v-else-if="enrolled">
      <Banner variant="success" data-testid="enrolled">The passkey is enrolled, and this link is spent. Log in with it now.</Banner>
      <Button variant="primary" block href="/" data-testid="to-login">Log in</Button>
    </template>
    <form v-else class="card__form" @submit.prevent="enrol">
      <p class="card__text">The passkey you create here is the only way to log in to ops. The link works once.</p>
      <PasskeysUnsupportedBanner v-if="!ops.supportsPasskeys" />
      <Banner v-if="problem" variant="danger" data-testid="enrol-problem">{{ problem }}</Banner>
      <Field id="label" v-model="label" label="Name of the passkey" hint="Optional, such as the device it lives on" maxlength="80" autocomplete="off" />
      <Button type="submit" variant="primary" block :loading="busy" :disabled="!ops.supportsPasskeys" data-testid="enrol">
        Create the passkey
      </Button>
    </form>
  </section>
</template>

<style scoped src="./card.css"></style>
