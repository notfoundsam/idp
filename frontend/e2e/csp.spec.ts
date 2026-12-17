import type { Page } from '@playwright/test'
import { ACME, newBrowser } from './support/login'
import { expect, test } from './support/test'

/** Adds a `<style>` element, which `style-src 'self'` blocks, and waits until the browser reports it. */
async function breakTheCsp(page: Page) {
  const reported = page.waitForEvent('console', (message) => message.text().includes('Content Security Policy'))
  await page.evaluate(() => {
    const style = document.createElement('style')
    style.textContent = 'body { color: red }'
    document.head.append(style)
  })
  await reported
}

test.describe('the CSP fixture', () => {
  test('passes a page that works within the CSP', async ({ page }) => {
    await page.goto(`${ACME}/login/`)
    await expect(page.locator('#app')).not.toBeEmpty()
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
