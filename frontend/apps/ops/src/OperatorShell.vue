<script setup lang="ts">
import type { OpsSession } from '@idp/api-client'
import { computed, onUnmounted, provide, ref, toRef } from 'vue'
import { RouterLink, RouterView } from 'vue-router'
import type { Ops } from './api'
import { OPS_CONTEXT } from './context'
import WorkingHoursBanner from './WorkingHoursBanner.vue'

const props = defineProps<{ ops: Ops; session: OpsSession }>()

const now = ref(Date.now())
const ticking = setInterval(() => (now.value = Date.now()), 30_000)
onUnmounted(() => clearInterval(ticking))

const open = computed(() => {
  const { openNow, nextOpening } = props.session.workingHours
  return openNow || (nextOpening !== null && now.value >= Date.parse(nextOpening))
})

provide(OPS_CONTEXT, { ops: props.ops, session: toRef(props, 'session'), open })
</script>

<template>
  <nav class="tabs" aria-label="Sections of ops">
    <RouterLink class="tabs__link" :to="{ name: 'requests' }" data-testid="nav-requests">Tenant requests</RouterLink>
    <RouterLink class="tabs__link" :to="{ name: 'tenants' }" data-testid="nav-tenants">Tenants</RouterLink>
    <RouterLink class="tabs__link" :to="{ name: 'products' }" data-testid="nav-products">Products</RouterLink>
    <RouterLink class="tabs__link" :to="{ name: 'operators' }" data-testid="nav-operators">Operators</RouterLink>
    <RouterLink class="tabs__link" :to="{ name: 'my-passkeys' }" data-testid="nav-passkeys">My passkeys</RouterLink>
  </nav>
  <div class="page">
    <WorkingHoursBanner v-if="!open" :hours="session.workingHours" />
    <RouterView :key="$route.path" />
  </div>
</template>

<style scoped>
.tabs {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
  margin-bottom: var(--space-4);
  border-bottom: 1px solid var(--color-border);
}

.tabs__link {
  display: inline-flex;
  align-items: center;
  min-height: var(--target-min);
  padding: var(--space-1) var(--space-3);
  border-bottom: 2px solid transparent;
  color: var(--color-text-muted);
  font-weight: var(--weight-medium);
  text-decoration: none;
}

.tabs__link:hover {
  color: var(--color-text);
}

.tabs__link.router-link-exact-active {
  border-bottom-color: var(--color-accent);
  color: var(--color-text);
}

.page {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  max-width: 1100px;
}
</style>
