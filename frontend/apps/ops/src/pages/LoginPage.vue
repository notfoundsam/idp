<script setup lang="ts">
import type { OpsSession } from '@idp/api-client'
import { Banner, Button } from '@idp/ui'
import { ref } from 'vue'
import { problemOf, type Ops } from '../api'
import PasskeysUnsupportedBanner from '../components/PasskeysUnsupportedBanner.vue'

const props = defineProps<{ ops: Ops }>()
const emit = defineEmits<{ 'signed-in': [session: OpsSession] }>()

const busy = ref(false)
const problem = ref<string | null>(null)

async function logIn() {
  busy.value = true
  problem.value = null
  try {
    emit('signed-in', await props.ops.logIn())
  } catch (error) {
    problem.value = problemOf(error, 'login')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="card" aria-labelledby="login-title">
    <h1 id="login-title">Log in to ops</h1>
    <p class="card__text">Operators log in with a passkey of this host alone.</p>
    <PasskeysUnsupportedBanner v-if="!ops.supportsPasskeys" />
    <Banner v-if="problem" variant="danger" data-testid="login-problem">{{ problem }}</Banner>
    <Button variant="primary" block :loading="busy" :disabled="!ops.supportsPasskeys" data-testid="login" @click="logIn">
      Log in with a passkey
    </Button>
  </section>
</template>

<style scoped src="./card.css"></style>
