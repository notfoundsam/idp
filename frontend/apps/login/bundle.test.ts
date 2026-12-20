// @vitest-environment node
import { fileURLToPath } from 'node:url'
import { build, type Plugin } from 'vite'
import { describe, expect, test } from 'vitest'

interface Output {
  type: 'chunk' | 'asset'
  fileName: string
  moduleIds?: string[]
  source?: string | Uint8Array
}

const root = fileURLToPath(new URL('.', import.meta.url))

/** The parts of `@idp/ui` that only the console uses, and the CSS classes each brings along. */
const CONSOLE_ONLY = [
  { component: 'ConfirmDialog', css: '.confirm' },
  { component: 'DataList', css: '.data-list' },
  { component: 'Dialog', css: '.dialog__body' },
  { component: 'Drawer', css: '.drawer' },
  { component: 'Menu', css: '.menu' },
  { component: 'UserMenu', css: '.user-menu' },
]

/** Stands in for a login that starts to use a part of the console, to prove that the check below sees it. */
const usingDrawer: Plugin = {
  name: 'using-drawer',
  transform(code, id) {
    if (!id.endsWith('/src/main.ts')) return null
    return `${code}\nimport { Drawer as UsedDrawer } from '@idp/ui'\nconsole.log(UsedDrawer)\n`
  },
}

async function bundle(plugins: Plugin[] = []) {
  const result = await build({
    root,
    configFile: `${root}vite.config.ts`,
    logLevel: 'silent',
    define: { __APP_VERSION__: JSON.stringify('1.0.0') },
    plugins,
    build: { write: false },
  })
  const outputs = (Array.isArray(result) ? result : [result]).flatMap((it) => ('output' in it ? (it.output as Output[]) : []))
  const modules = outputs.flatMap((it) => it.moduleIds ?? [])
  const css = outputs
    .filter((it) => it.fileName.endsWith('.css'))
    .map((it) => (typeof it.source === 'string' ? it.source : new TextDecoder().decode(it.source)))
    .join('\n')
  return {
    reka: modules.filter((id) => id.includes('/node_modules/reka-ui/')),
    components: CONSOLE_ONLY.filter(({ component }) => modules.some((id) => id.includes(`/packages/ui/src/components/${component}.vue`))).map(
      (it) => it.component,
    ),
    styles: CONSOLE_ONLY.filter(({ css: selector }) => new RegExp(`\\${selector}[\\[{ ,:-]`).test(css)).map((it) => it.component),
  }
}

describe('the bundle of the login', { timeout: 120_000 }, () => {
  test('carries neither Reka UI nor the components of the console, though it imports @idp/ui through its barrel', async () => {
    const built = await bundle()
    expect(built.reka).toEqual([])
    expect(built.components).toEqual([])
    expect(built.styles).toEqual([])
  })

  test('would carry them once the login used one, so the check above can fail', async () => {
    const built = await bundle([usingDrawer])
    expect(built.reka.length).toBeGreaterThan(0)
    expect(built.components).toContain('Drawer')
    expect(built.styles).toContain('Drawer')
  })
})
