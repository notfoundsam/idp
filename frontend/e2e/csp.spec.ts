import type { Page } from '@playwright/test'
import { ACME, newBrowser } from './support/login'
import { expect, test } from './support/test'

/**
 * Adds a `<style>` element, which `style-src 'self'` blocks, and waits for the page's own event of the violation, which names no
 * wording of the console that the fixture reads. It never fails the test itself, so only the fixture can, and when the browser
 * reports nothing a `test.fail()` below passes unexpectedly and fails the run.
 */
async function breakTheCsp(page: Page) {
  await page.evaluate(
    () =>
      new Promise<void>((resolve) => {
        document.addEventListener('securitypolicyviolation', () => resolve(), { once: true })
        setTimeout(resolve, 5_000)
        const style = document.createElement('style')
        style.textContent = 'body { color: red }'
        document.head.append(style)
      }),
  )
}

test.describe('the CSP fixture', () => {
  test('passes a page that works within the CSP', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.locator('#app')).not.toBeEmpty()
  })

  test('hears the violation the browser reports on the console', async ({ page, browser, cspWatch }) => {
    await page.goto(`${ACME}/login/`)
    await breakTheCsp(page)
    const violations = await cspWatch.take(browser)
    expect(violations).toHaveLength(1)
    expect(violations[0]).toContain(`${ACME}/login/`)
  })

  test('fails a test whose page breaks the CSP', async ({ page }) => {
    test.fail()
    await page.goto(`${ACME}/login/`)
    await breakTheCsp(page)
  })

  test('fails a test whose page breaks the CSP in a browser context the test opened itself', async ({ browser }) => {
    test.fail()
    const { context, page } = await newBrowser(browser)
    await page.goto(`${ACME}/login/`)
    await breakTheCsp(page)
    await context.close()
  })
})
