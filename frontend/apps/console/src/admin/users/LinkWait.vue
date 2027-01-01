<script setup lang="ts">
import { Banner } from '@idp/ui'
import { onMounted, useTemplateRef } from 'vue'

/** Why a page that waits for links did not let the admin leave. The button that waits may be below the edge of the screen. */
const banner = useTemplateRef<{ $el: HTMLElement }>('banner')
onMounted(() => banner.value?.$el.scrollIntoView({ block: 'nearest' }))
</script>

<template>
  <Banner ref="banner"><slot /></Banner>
</template>
