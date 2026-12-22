<script lang="ts">
export interface MenuItem {
  readonly label: string
  readonly select: () => void
  readonly danger?: boolean
  readonly disabled?: boolean
}
</script>

<script setup lang="ts">
import { Ellipsis } from '@lucide/vue'
import { DropdownMenuContent, DropdownMenuItem, DropdownMenuPortal, DropdownMenuRoot, DropdownMenuTrigger } from 'reka-ui'
import { useTemplateRef } from 'vue'
import { useSelectAfterClose } from './selectAfterClose'

defineProps<{
  /** The accessible name of the trigger, which names what the menu acts on, such as "Actions for sp.example.com". */
  label: string
  items: readonly MenuItem[]
}>()
const trigger = useTemplateRef<InstanceType<typeof DropdownMenuTrigger>>('trigger')
const { choose, closed } = useSelectAfterClose(trigger)
</script>

<template>
  <DropdownMenuRoot :modal="false">
    <DropdownMenuTrigger ref="trigger" class="menu__trigger" :aria-label="label">
      <Ellipsis :size="20" aria-hidden="true" />
    </DropdownMenuTrigger>
    <DropdownMenuPortal>
      <DropdownMenuContent class="menu" align="end" :side-offset="4" loop @close-auto-focus="closed">
        <DropdownMenuItem
          v-for="item in items"
          :key="item.label"
          class="menu__item"
          :class="{ 'menu__item--danger': item.danger }"
          :disabled="item.disabled"
          @select="choose(item)"
        >
          {{ item.label }}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenuPortal>
  </DropdownMenuRoot>
</template>

<style scoped src="./menu.css"></style>
