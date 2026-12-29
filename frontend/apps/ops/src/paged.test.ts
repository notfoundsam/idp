import type { OpsPageCursor } from '@idp/api-client'
import { expect, test } from 'vitest'
import { usePaged } from './paged'

type Page = { items: string[]; next: OpsPageCursor | null }

test('a page of a list that was started anew meanwhile is dropped', async () => {
  const answers: ((page: Page) => void)[] = []
  const list = usePaged<string>(() => new Promise<Page>((resolve) => answers.push(resolve)))
  const slow = list.load()
  const quick = list.load()
  answers[1]?.({ items: ['new'], next: null })
  await quick
  answers[0]?.({ items: ['old'], next: { before: '2026-12-01T00:00:00Z', beforeId: 'o' } })
  await slow
  expect(list.items.value).toEqual(['new'])
  expect(list.next.value).toBeNull()
  expect(list.loading.value).toBe(false)
})
