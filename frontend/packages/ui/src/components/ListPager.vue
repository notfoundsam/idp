<script setup lang="ts">
import { ChevronLeft, ChevronRight } from '@lucide/vue'
import { computed } from 'vue'
import { UI_TEXTS, useI18n } from '../i18n'
import Button from './Button.vue'

/** Leads through a list that comes in pages of [size], and says which part of it shows. Hidden while everything fits on one page. */
const props = defineProps<{
  /** Counted from 1. */
  page: number
  size: number
  total: number
}>()
defineEmits<{ go: [page: number] }>()
const { t } = useI18n(UI_TEXTS)

const last = computed(() => Math.max(1, Math.ceil(props.total / props.size)))
const from = computed(() => (props.page - 1) * props.size + 1)
const to = computed(() => Math.min(props.page * props.size, props.total))
</script>

<template>
  <nav v-if="last > 1" class="pager" :aria-label="t('pager.label')">
    <p class="pager__range" data-testid="pager-range">{{ t('pager.range', { from, to, total }) }}</p>
    <div class="pager__buttons">
      <Button :disabled="page <= 1" @click="$emit('go', page - 1)"><ChevronLeft :size="18" aria-hidden="true" />{{ t('pager.back') }}</Button>
      <Button :disabled="page >= last" @click="$emit('go', page + 1)">{{ t('pager.next') }}<ChevronRight :size="18" aria-hidden="true" /></Button>
    </div>
  </nav>
</template>

<style scoped>
.pager {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
}

.pager__range {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.pager__buttons {
  display: flex;
  gap: var(--space-2);
}
</style>
