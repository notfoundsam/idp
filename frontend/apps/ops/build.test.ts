// @vitest-environment node
import { fileURLToPath } from 'node:url'
import { resolveConfig } from 'vite'
import { afterEach, describe, expect, test } from 'vitest'

const root = fileURLToPath(new URL('.', import.meta.url))

const resolved = () => resolveConfig({ root, configFile: `${root}vite.config.ts`, logLevel: 'silent' }, 'build')

describe('the build of ops', () => {
  afterEach(() => {
    delete process.env.WEB_OUT_DIR
  })

  test('goes into its own dist for the jar of ops, also when the release names the shared directory of the pages', async () => {
    process.env.WEB_OUT_DIR = '/app/frontend/release'
    const config = await resolved()
    expect(config.build.outDir).toBe('dist')
    expect(config.build.emptyOutDir).toBe(true)
  })

  test('is served at the root of the host of ops, with no data: URLs for the CSP', async () => {
    const config = await resolved()
    expect(config.base).toBe('/')
    expect(config.build.assetsInlineLimit).toBe(0)
  })
})
