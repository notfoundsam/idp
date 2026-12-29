import AxeBuilder from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

/** What fails a page: axe's own scale also has `minor` and `moderate`, which a test reports nowhere. */
const BLOCKING = ['serious', 'critical']

/**
 * Checks that the styles reach what the page shows now, and runs axe over it, with the rules of WCAG 2.1 A and AA and axe's best practices, and fails on every
 * `serious` or `critical` violation, naming the rule and the elements.
 */
export async function expectAccessible(page: Page) {
  await expectStyled(page)
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'best-practice']).analyze()
  const blocking = results.violations
    .filter((it) => BLOCKING.includes(it.impact ?? ''))
    .map((it) => `${it.id} (${it.impact}): ${it.help} at ${it.nodes.map((node) => node.target.join(' ')).join(', ')}`)
  expect(blocking, `serious and critical violations of axe at ${page.url()}`).toEqual([])
}

/**
 * Fails on an element whose class has scoped styles while none of them reach it. Vue puts the scope on the root of a component, so the
 * class on a part inside a component of a library looks right in the template and leaves the part bare.
 */
export async function expectStyled(page: Page) {
  const bare = await page.evaluate(() => {
    const SCOPED = /\.([a-z][\w-]*)\[(data-v-[0-9a-f]+)\]/g
    const scopes = new Map<string, Set<string>>()
    const read = (rules: CSSRuleList) => {
      for (const rule of rules) {
        if (rule instanceof CSSStyleRule) {
          for (const [, name = '', scope = ''] of rule.selectorText.matchAll(SCOPED)) scopes.set(name, (scopes.get(name) ?? new Set()).add(scope))
        } else if (rule instanceof CSSGroupingRule) read(rule.cssRules)
      }
    }
    for (const sheet of document.styleSheets) read(sheet.cssRules)
    const found = new Set<string>()
    for (const [name, wanted] of scopes) {
      for (const element of document.getElementsByClassName(name)) {
        if (![...wanted].some((scope) => element.hasAttribute(scope))) found.add(`<${element.localName} class="${element.getAttribute('class')}"> misses .${name}`)
      }
    }
    return [...found]
  })
  expect(bare, `elements without the styles of their class at ${page.url()}`).toEqual([])
}
