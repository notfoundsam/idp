import { defineConfig, devices } from '@playwright/test'
import { createHash, X509Certificate } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { DOMAIN, host } from './support/domain'

const certificates = process.env.CERTS_DIR ?? '../../dev-tools/certs'

/**
 * Chromium on Linux keeps its trust in an NSS database, and the image has no tool to add the mkcert CA there. Trusting the key of
 * the certificate Traefik serves gives the same: no certificate error, so the pages are a secure context and passkeys work.
 */
const served = new X509Certificate(readFileSync(`${certificates}/${DOMAIN}.pem`))
const spki = createHash('sha256').update(served.publicKey.export({ type: 'spki', format: 'der' })).digest('base64')

/**
 * Traefik serves every tenant host, but the hosts file of the container names only the fixed ones. So Chromium resolves any host of
 * the domain as `acme`, and a tenant that a test creates under a random name is reachable too. Requests of Node still need a host
 * of the hosts file.
 */
const tenantHosts = `MAP *.${DOMAIN} ${host('acme')}`

/** The specs of the project `mobile`, a phone with a touch screen. They hold invitations that work once, so `chromium` skips them. */
const PHONE_SPECS = ['mobile.spec.ts', 'languages.spec.ts']

export default defineConfig({
  testDir: '.',
  testMatch: '*.spec.ts',
  workers: 1,
  forbidOnly: Boolean(process.env.CI),
  reporter: [['list'], ['html', { open: 'never' }]],
  timeout: 90_000,
  expect: { timeout: 10_000 },
  use: {
    trace: 'retain-on-failure',
    locale: 'en-US',
    launchOptions: { args: [`--ignore-certificate-errors-spki-list=${spki}`, `--host-resolver-rules=${tenantHosts}`] },
  },
  projects: [
    { name: 'chromium', use: { ...devices['Desktop Chrome'] }, testIgnore: PHONE_SPECS },
    {
      name: 'mobile',
      use: { ...devices['Desktop Chrome'], viewport: { width: 390, height: 844 }, deviceScaleFactor: 3, isMobile: true, hasTouch: true },
      testMatch: PHONE_SPECS,
    },
  ],
})
