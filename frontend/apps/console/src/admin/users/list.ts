import type { ListedUser } from '@idp/api-client'
import { computed, nextTick, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

/** Which page of a list shows is in the address, so going back from a card keeps it. [top] is where a new page starts. */
export function useListPage(top: () => HTMLElement | null | undefined) {
  const route = useRoute()
  const router = useRouter()
  const page = computed(() => {
    const wanted = Number(route.query.page ?? 1)
    return Number.isSafeInteger(wanted) && wanted > 0 ? wanted : 1
  })
  const pageOf = (to: number) => ({ query: { ...route.query, page: to === 1 ? undefined : String(to) } })

  /** The new page starts in sight, and a keyboard or a screen reader goes on from there. */
  async function go(to: number) {
    await router.push(pageOf(to))
    await nextTick()
    top()?.scrollIntoView()
    top()?.focus({ preventScroll: true })
  }

  /** The list became shorter, or a link is old: the last page there is shows instead of an empty one. */
  const goToLast = (total: number, size: number) => router.replace(pageOf(Math.ceil(total / size)))

  return { page, go, goToLast }
}

/** Only users the list shows are selected, so nothing happens to anybody unseen. */
export function useSelection(shown: () => readonly ListedUser[]) {
  const picked = ref<string[]>([])
  const selected = computed({
    get: () =>
      shown()
        .map((it) => it.id)
        .filter((id) => picked.value.includes(id)),
    set: (ids) => {
      picked.value = ids
    },
  })
  const everybody = computed({
    get: () => shown().length > 0 && selected.value.length === shown().length,
    set: (all) => {
      picked.value = all ? shown().map((it) => it.id) : []
    },
  })
  return { selected, everybody }
}
