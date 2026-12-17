<script setup lang="ts">
defineProps<{ what: string }>()
</script>

<template>
  <aside role="note" data-testid="hub-banner">
    <p><strong>Available in the hub.</strong> {{ what }} Your plan does not include this.</p>
    <p v-if="$slots.default"><slot /></p>
  </aside>
</template>
