import type { OpsPageCursor } from '@idp/api-client'
import { ref, shallowRef } from 'vue'
import { problemOf } from './api'

/**
 * A list that [read] gives page by page. A page that comes after [load] started the list anew belongs to the list before, so it is
 * dropped.
 */
export function usePaged<T>(read: (cursor?: OpsPageCursor) => Promise<{ items: readonly T[]; next: OpsPageCursor | null }>) {
  const items = shallowRef<readonly T[] | null>(null)
  const next = shallowRef<OpsPageCursor | null>(null)
  const problem = ref<string | null>(null)
  const loading = ref(false)
  let list = 0

  async function add(before: readonly T[], cursor?: OpsPageCursor) {
    const current = list
    loading.value = true
    problem.value = null
    try {
      const page = await read(cursor)
      if (current !== list) return
      items.value = [...before, ...page.items]
      next.value = page.next
    } catch (error) {
      if (current === list) problem.value = problemOf(error, 'load')
    } finally {
      if (current === list) loading.value = false
    }
  }

  return {
    items,
    next,
    problem,
    loading,
    load() {
      list++
      items.value = null
      next.value = null
      return add([])
    },
    more: () => add(items.value ?? [], next.value ?? undefined),
  }
}
