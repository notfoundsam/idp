import AxeBuilder from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

/** What fails a page: axe's own scale also has `minor` and `moderate`, which a test reports nowhere. */
const BLOCKING = ['serious', 'critical']

/**
 * Runs axe over what the page shows now, with the rules of WCAG 2.1 A and AA and axe's best practices, and fails on every
 * `serious` or `critical` violation, naming the rule and the elements.
 */
export async function expectAccessible(page: Page) {
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'best-practice']).analyze()
  const blocking = results.violations
    .filter((it) => BLOCKING.includes(it.impact ?? ''))
    .map((it) => `${it.id} (${it.impact}): ${it.help} at ${it.nodes.map((node) => node.target.join(' ')).join(', ')}`)
  expect(blocking, `serious and critical violations of axe at ${page.url()}`).toEqual([])
}
