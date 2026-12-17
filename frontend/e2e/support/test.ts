import { test as base, expect, type Browser, type BrowserContext } from '@playwright/test'
import { cspViolations } from './login'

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
    cspViolations(context, this.violations)
  }
}

/**
 * Every test fails on a violation of the CSP, in any page it opened, so a page shown with the real headers of nginx proves that it
 * works within them. A violation in a `beforeAll` fails the first test after it.
 */
export const test = base.extend<{ cspFree: undefined }, { cspWatch: CspWatch }>({
  cspWatch: [async ({ browser }, use) => use(new CspWatch(browser)), { scope: 'worker', auto: true }],
  cspFree: [
    async ({ context, cspWatch }, use) => {
      cspWatch.watch(context)
      await use(undefined)
      expect(cspWatch.violations.splice(0), 'violations of the CSP').toEqual([])
    },
    { auto: true },
  ],
})

export { expect }
