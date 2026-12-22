// @vitest-environment node
import { fileURLToPath } from 'node:url'
import { build, type Plugin } from 'vite'
import { describe, expect, test } from 'vitest'
import { VENDOR } from './vite.config'

interface Chunk {
  type: 'chunk' | 'asset'
  name: string
  fileName: string
  isEntry?: boolean
  moduleIds?: string[]
}

const root = fileURLToPath(new URL('.', import.meta.url))

/** Stands in for a change of the app alone: a text in a module of the entry and a key in a module only the admin pages load. */
const EDITS: readonly (readonly [file: string, from: string, to: string])[] = [
  ['/src/context.ts', 'The console is not provided', 'The console is missing'],
  ['/src/admin/admin.ts', 'signing-keys', 'signing-key-list'],
]
const edited = new Set<string>()
const editedApp: Plugin = {
  name: 'edited-app',
  transform(code, id) {
    const edit = EDITS.find(([file]) => id.endsWith(file))
    if (edit === undefined) return null
    const changed = code.replace(edit[1], edit[2])
    if (changed !== code) edited.add(edit[0])
    return changed
  },
}

async function chunks(options: { version?: string; plugins?: Plugin[] } = {}): Promise<Chunk[]> {
  const result = await build({
    root,
    configFile: `${root}vite.config.ts`,
    logLevel: 'silent',
    define: { __APP_VERSION__: JSON.stringify(options.version ?? '1.0.0') },
    plugins: options.plugins ?? [],
    build: { write: false },
  })
  const outputs = Array.isArray(result) ? result : [result]
  return outputs.flatMap((it) => ('output' in it ? (it.output as Chunk[]) : [])).filter((it) => it.type === 'chunk')
}

const vendorOf = (all: Chunk[]) => {
  const vendor = all.filter((it) => it.name === VENDOR)
  expect(vendor).toHaveLength(1)
  return vendor[0] as Chunk
}

const appFiles = (all: Chunk[]) => all.filter((it) => it.name !== VENDOR).map((it) => it.fileName)

describe('the vendor chunk', { timeout: 120_000 }, () => {
  test('holds Vue, Vue Router, Pinia and TanStack Query, and nothing of the app', async () => {
    const all = await chunks()
    const vendor = vendorOf(all)
    expect(vendor.fileName).toMatch(/^assets\/vendor-[A-Za-z0-9_-]+\.js$/)
    const modules = vendor.moduleIds ?? []
    for (const library of ['@vue/runtime-core', 'vue-router', 'pinia', '@tanstack/vue-query', '@tanstack/query-core']) {
      expect(modules.some((id) => id.includes(`/node_modules/${library}/`))).toBe(true)
    }
    expect(modules.filter((id) => !id.includes('/node_modules/'))).toEqual([])
    const elsewhere = all.filter((it) => it.name !== VENDOR).flatMap((it) => it.moduleIds ?? [])
    expect(elsewhere.filter((id) => id.includes('/node_modules/'))).toEqual([])
  })

  test('keeps its hash when only the app changes, so browsers keep it cached across such a release', async () => {
    const before = await chunks()
    const changed = await chunks({ plugins: [editedApp] })
    const released = await chunks({ version: '1.1.0' })

    expect(edited).toEqual(new Set(EDITS.map(([file]) => file)))
    expect(vendorOf(changed).fileName).toBe(vendorOf(before).fileName)
    expect(vendorOf(released).fileName).toBe(vendorOf(before).fileName)
    expect(appFiles(changed)).not.toEqual(appFiles(before))
    expect(appFiles(released)).not.toEqual(appFiles(before))

    const lazy = before.find((it) => it.moduleIds?.some((id) => id.endsWith('/src/admin/admin.ts')))
    expect(lazy?.isEntry).toBe(false)
    expect(appFiles(changed)).not.toContain(lazy?.fileName)
  })
})
