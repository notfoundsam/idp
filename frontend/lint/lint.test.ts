import { ESLint } from 'eslint'
import { fileURLToPath } from 'node:url'
import { describe, expect, test } from 'vitest'

const eslint = new ESLint({ cwd: fileURLToPath(new URL('..', import.meta.url)) })

async function problems(code: string, file = 'apps/login/src/fixture.ts') {
  const [result] = await eslint.lintText(code, { filePath: file })
  return (result?.messages ?? []).map((message) => message.ruleId ?? message.message)
}

describe('the lint refuses', () => {
  test.each([
    ['eval', 'eval("1")', 'no-eval'],
    ['a string run as code by a timer', 'setTimeout("alert(1)", 1)', 'no-implied-eval'],
    ['the Function constructor', 'new Function("return 1")', 'no-new-func'],
    ['loose equality', 'export const same = (a: unknown, b: unknown) => a == b', 'eqeqeq'],
    ['a listener for postMessage', 'window.addEventListener("message", () => {})', 'no-restricted-syntax'],
    ['a handler for postMessage', 'window.onmessage = () => {}', 'no-restricted-syntax'],
    ['HTML written into an element', 'document.body.innerHTML = location.hash', 'no-restricted-syntax'],
    ['HTML inserted next to an element', 'document.body.insertAdjacentHTML("beforeend", location.hash)', 'no-restricted-syntax'],
    ['document.write', 'document.write(location.hash)', 'no-restricted-syntax'],
    ['an object keyed by any string', 'export type Users = Record<string, number>', 'no-restricted-syntax'],
    ['an index signature', 'export interface Users { [login: string]: number }', 'no-restricted-syntax'],
    ['a javascript: URL', 'location.href = "javascript:alert(1)"', 'no-script-url'],
  ])('%s', async (_, code, rule) => {
    expect(await problems(code)).toContain(rule)
  })

  test('v-html in a component', async () => {
    expect(await problems('<template><p v-html="text"></p></template>', 'apps/login/src/LintFixture.vue')).toContain('vue/no-v-html')
  })

  test('a static inline style, which the CSP of the pages blocks', async () => {
    expect(await problems('<template><p style="color: red">text</p></template>', 'apps/login/src/LintFixture.vue')).toContain(
      'vue/no-static-inline-styles',
    )
  })

  test.each([
    ['a part that creates <style> elements', "import { SelectViewport } from 'reka-ui'\nexport const part = SelectViewport"],
    ['every part at once', "import * as Reka from 'reka-ui'\nexport const parts = Reka"],
    ['a part from a path of the package', "import { ScrollAreaViewport } from 'reka-ui/dist/ScrollArea'\nexport const part = ScrollAreaViewport"],
  ])('%s of Reka UI, which the CSP of the pages blocks', async (_, code) => {
    expect(await problems(code, 'packages/ui/src/fixture.ts')).toContain('no-restricted-imports')
  })

  test('a part of Reka UI imported in a component, which the CSP of the pages blocks', async () => {
    const code = "<script setup lang=\"ts\">\nimport { SelectViewport } from 'reka-ui'\n</script>\n<template><SelectViewport /></template>"
    expect(await problems(code, 'packages/ui/src/LintFixture.vue')).toContain('no-restricted-imports')
  })

  test.each([
    ['test', "import { test } from '@playwright/test'\ntest('a page', () => {})"],
    ['expect', "import { expect } from '@playwright/test'\nexport const check = expect"],
  ])('%s of Playwright itself in a spec, which would skip the fixture of the CSP', async (_, code) => {
    expect(await problems(code, 'e2e/fixture.spec.ts')).toContain('no-restricted-imports')
  })

  test('loose equality in a component', async () => {
    const code = '<script setup lang="ts">\nconst a: unknown = 1\nexport const same = a == 1\n</script>\n<template><p /></template>'
    expect(await problems(code, 'apps/login/src/LintFixture.vue')).toContain('eqeqeq')
  })
})

describe('the lint accepts', () => {
  test('data with outside keys in a Map', async () => {
    expect(await problems('export const users = new Map<string, number>()\nexport const same = (a: unknown) => a === 1')).toEqual([])
  })

  test('text bound in a template', async () => {
    expect(await problems('<template><p>{{ text }}</p></template>', 'apps/login/src/LintFixture.vue')).toEqual([])
  })

  test('a style bound to a value, which the CSSOM sets past the CSP', async () => {
    const code = '<script setup lang="ts">\nconst width = 1\n</script>\n<template><p :style="{ width: `${width}px` }">text</p></template>'
    expect(await problems(code, 'apps/login/src/LintFixture.vue')).toEqual([])
  })

  test('the parts of Reka UI that style through the CSSOM alone', async () => {
    const code = "import { AlertDialogRoot, DialogContent, DropdownMenuItem } from 'reka-ui'\nexport const parts = [AlertDialogRoot, DialogContent, DropdownMenuItem]"
    expect(await problems(code, 'packages/ui/src/fixture.ts')).toEqual([])
  })

  test('the types of Playwright and its test in the support of the specs', async () => {
    expect(await problems("import type { Page } from '@playwright/test'\nexport const page = (it: Page) => it", 'e2e/fixture.spec.ts')).toEqual([])
    expect(await problems("import { test } from '@playwright/test'\nexport const base = test", 'e2e/support/fixture.ts')).toEqual([])
  })

  test('generated code, which it does not read', async () => {
    expect(await eslint.isPathIgnored('packages/api-client/src/generated/auth.ts')).toBe(true)
  })
})
