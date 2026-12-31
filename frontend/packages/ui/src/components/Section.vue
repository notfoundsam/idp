<script setup lang="ts">
import { inject, onMounted, provide, useId, useTemplateRef } from 'vue'
import { LANDING, SECTION_ANCHOR } from '../landing'

const props = withDefaults(
  defineProps<{
    title?: string
    description?: string
    /** Holds actions that cannot be undone, such as the danger zone of a page. */
    danger?: boolean
    /** Names the section in the address of its page, so that a link can lead to it. */
    anchor?: string
  }>(),
  { danger: false },
)
const titleId = useId()
const section = useTemplateRef<HTMLElement>('section')
const landsOn = inject(LANDING, () => false)

if (props.anchor !== undefined) provide(SECTION_ANCHOR, props.anchor)
/** The browser looks for the anchor before the page has read what it shows, so the section scrolls to itself. */
onMounted(() => {
  if (props.anchor !== undefined && landsOn(props.anchor)) section.value?.scrollIntoView()
})
</script>

<template>
  <section :id="anchor" ref="section" class="section" :class="{ 'section--danger': danger }" :aria-labelledby="title ? titleId : undefined">
    <header v-if="title || $slots.actions" class="section__header">
      <div class="section__heading">
        <h2 v-if="title" :id="titleId" class="section__title">{{ title }}</h2>
        <p v-if="description" class="section__description">{{ description }}</p>
      </div>
      <div v-if="$slots.actions" class="section__actions"><slot name="actions" /></div>
    </header>
    <div class="section__body"><slot /></div>
  </section>
</template>

<style scoped>
.section {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  padding: var(--space-4);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.section--danger {
  border-color: var(--color-danger-border);
}

.section__header {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.section__heading {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}

.section__title {
  font-size: var(--text-lg);
}

.section__description {
  color: var(--color-text-muted);
  font-size: var(--text-sm);
}

.section__actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.section__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

@media (min-width: 640px) {
  .section {
    padding: var(--space-6);
  }

  .section__header {
    flex-direction: row;
    align-items: flex-start;
    justify-content: space-between;
  }

  .section__actions {
    flex: none;
  }
}
</style>
