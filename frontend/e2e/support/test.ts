import { test as base, expect, type Browser, type BrowserContext, type Page } from '@playwright/test'

/** Collects what the CSP blocks in the pages of [context] into [violations]. */
function collectViolations(context: BrowserContext, violations: string[]) {
  context.on('console', (message) => {
    if (message.text().includes('Content Security Policy')) violations.push(`${message.page()?.url() ?? 'a page'}: ${message.text()}`)
  })
}

/** Watches every browser context of a worker, also those a spec opens itself and keeps across its tests. */
class CspWatch {
  readonly violations: string[] = []
  private readonly watched = new WeakSet<BrowserContext>()

  constructor(browser: Browser) {
    browser.on('context', (context) => this.watch(context))
  }

  watch(context: BrowserContext) {
    if (this.watched.has(context)) return
    this.watched.add(context)
    collectViolations(context, this.violations)
  }

  /**
   * The violations reported so far, after a round trip to every open page: the browser sends its events in order, so a report of the
   * page before the answer has reached the watch by then, and a late one is not charged to the next test.
   */
  async take(browser: Browser): Promise<string[]> {
    const answered = (page: Page) => Promise.race([page.evaluate(() => 0).catch(() => 0), new Promise((resolve) => setTimeout(resolve, 2_000))])
    await Promise.all(browser.contexts().flatMap((context) => context.pages().map(answered)))
    return this.violations.splice(0)
  }
}

/**
 * Every test fails on a violation of the CSP, in any page it opened, so a page shown with the real headers of nginx proves that it
 * works within them. A violation in a `beforeAll` fails the first test after it.
 */
export const test = base.extend<{ cspFree: undefined }, { cspWatch: CspWatch }>({
  cspWatch: [async ({ browser }, use) => use(new CspWatch(browser)), { scope: 'worker', auto: true }],
  cspFree: [
    async ({ browser, context, cspWatch }, use) => {
      cspWatch.watch(context)
      await use(undefined)
      expect(await cspWatch.take(browser), 'violations of the CSP').toEqual([])
    },
    { auto: true },
  ],
})

export { expect }
