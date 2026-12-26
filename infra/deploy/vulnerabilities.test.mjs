import assert from 'node:assert/strict'
import { test } from 'node:test'
import { overdueUpdates, parseOptions as parseUpdateOptions, silence } from './updates.mjs'
import { checkAcceptances, DEADLINES, emptySboms, findingsOf, judge, parseOptions } from './vulnerabilities.mjs'

const NOW = Date.parse('2026-11-10T00:00:00Z')
const DAY = 86_400_000
const ago = (days) => new Date(NOW - days * DAY).toISOString()
const finding = (fields) => ({ VulnerabilityID: 'CVE-2026-1', PkgName: 'org.example:lib', InstalledVersion: '1.0', FixedVersion: '1.1', ...fields })
const report = (...vulnerabilities) => ({ Results: [{ Target: 'bom.json', Vulnerabilities: vulnerabilities }] })

test('the time frames are those of docs/security/dependencies.md', () => {
  assert.deepEqual(DEADLINES, { CRITICAL: 7, HIGH: 30, MEDIUM: 90, LOW: 180, UNKNOWN: 90 })
})

test('a vulnerability within its time frame is open, one past it stops the release', () => {
  const { breaches, open } = judge(
    [
      finding({ VulnerabilityID: 'CVE-critical-new', Severity: 'CRITICAL', PublishedDate: ago(6) }),
      finding({ VulnerabilityID: 'CVE-critical-old', Severity: 'CRITICAL', PublishedDate: ago(8) }),
      finding({ VulnerabilityID: 'CVE-high-old', Severity: 'HIGH', PublishedDate: ago(31) }),
      finding({ VulnerabilityID: 'CVE-medium', Severity: 'MEDIUM', PublishedDate: ago(60) }),
      finding({ VulnerabilityID: 'CVE-low', Severity: 'LOW', PublishedDate: ago(170) }),
    ],
    [],
    NOW,
  )
  assert.deepEqual(
    breaches.map((it) => it.split(' ')[1]),
    ['CVE-critical-old', 'CVE-high-old'],
  )
  assert.equal(open.length, 3)
  assert.match(breaches[0], /^CRITICAL CVE-critical-old in org.example:lib 1.0, fixed in 1.1, due 2026-11-09$/)
})

test('a vulnerability without a date or with a severity of its own counts as overdue or as unknown', () => {
  const { breaches } = judge([finding({ Severity: 'HIGH' }), finding({ VulnerabilityID: 'CVE-2', Severity: 'WHATEVER', PublishedDate: ago(91) })], [], NOW)
  assert.equal(breaches.length, 2)
  assert.match(breaches[0], /no publication date/)
  assert.match(breaches[1], /^UNKNOWN/)
})

test('an acceptance with a reason lets the release go on until its date, and never for more than 90 days', () => {
  const overdue = finding({ Severity: 'CRITICAL', PublishedDate: ago(30), FixedVersion: '' })
  const accepted = [{ id: 'CVE-2026-1', package: 'org.example:lib', reason: 'Not reachable: only the CLI parses such files', until: '2026-12-01' }]
  assert.deepEqual(judge([overdue], accepted, NOW).breaches, [])
  assert.match(judge([overdue], accepted, NOW).open[0], /no fix yet.*accepted until 2026-12-01: Not reachable/)
  assert.equal(judge([overdue], [{ ...accepted[0], until: '2026-11-01' }], NOW).breaches.length, 1)
  assert.equal(judge([overdue], [{ ...accepted[0], package: 'other' }], NOW).breaches.length, 1)
  assert.deepEqual(checkAcceptances(accepted, NOW), [])
  assert.match(checkAcceptances([{ ...accepted[0], until: '2027-06-01' }], NOW)[0], /runs past 90 days/)
  assert.match(checkAcceptances([{ ...accepted[0], reason: ' ' }], NOW)[0], /needs id, package, reason and until/)
})

test('an SBOM without components fails, since a scan of it finds nothing', () => {
  assert.deepEqual(emptySboms([{ path: 'backend.cdx.json', bom: { components: [{ purl: 'pkg:maven/a/b@1' }] } }, { path: 'idp-login.cdx.json', bom: {} }]), [
    'idp-login.cdx.json lists no component',
  ])
})

test('the reports of both SBOMs are read once per advisory and package version', () => {
  const one = finding({ Severity: 'LOW', PublishedDate: ago(1) })
  assert.equal(findingsOf([report(one), report(one, finding({ InstalledVersion: '0.9' })), { Results: [{ Target: 'x' }] }]).length, 2)
})

test('the weekly check finds what is going to stop a release, also once an acceptance ends', () => {
  const soon = finding({ Severity: 'HIGH', PublishedDate: ago(20) })
  assert.equal(judge([soon], [], NOW).breaches.length, 0)
  assert.equal(judge([soon], [], NOW + 14 * DAY).breaches.length, 1)
  const accepted = [{ id: 'CVE-2026-1', package: 'org.example:lib', reason: 'Not reachable', until: '2026-11-20' }]
  assert.equal(judge([soon], accepted, NOW + 14 * DAY).breaches.length, 1)
})

test('the check of the vulnerabilities takes the days to look ahead, none by default', () => {
  const files = ['--sbom', 'a.cdx.json', '--report', 'a.trivy.json', '--accepted', 'accepted.json']
  assert.equal(parseOptions(files).ahead, 0)
  assert.equal(parseOptions([...files, '--ahead', '14']).ahead, 14)
  for (const wrong of ['', 'x', '1.5', '100']) assert.throws(() => parseOptions([...files, `--ahead=${wrong}`]), /Usage/)
  assert.throws(() => parseOptions(files.slice(2)), /Usage/)
})

test('a pull request of Dependabot open past its time frame stops the release, a major one after 90 days', () => {
  const open = (number, title, days) => ({ number, title, state: 'OPEN', createdAt: ago(days) })
  const pulls = [
    open(1, 'chore(deps): bump vue from 3.5.44 to 3.5.45 in /frontend', 29),
    open(2, 'chore(deps): bump kotest from 6.2.6 to 6.2.7 in /backend', 31),
    open(3, 'chore(deps): bump spring-boot from 4.2.1 to 5.0.0 in /backend', 60),
    open(4, 'chore(deps): bump traefik from v3.8.2 to v4.0.0', 91),
    open(5, 'chore(deps): bump the actions group with 2 updates', 31),
    { ...open(6, 'chore(deps): bump vite from 8.3.5 to 8.4.4 in /frontend', 200), state: 'CLOSED' },
    { ...open(7, 'chore(deps): bump pinia from 4.1.0 to 4.1.1 in /frontend', 200), state: 'MERGED' },
  ]
  assert.deepEqual(overdueUpdates(pulls, NOW), [
    '#2 chore(deps): bump kotest from 6.2.6 to 6.2.7 in /backend (minor or patch), due 2026-11-09',
    '#4 chore(deps): bump traefik from v3.8.2 to v4.0.0 (major), due 2026-11-09',
    '#5 chore(deps): bump the actions group with 2 updates (minor or patch), due 2026-11-09',
  ])
  assert.equal(overdueUpdates([{ number: 8, title: 'x', state: 'OPEN' }], NOW).length, 1)
})

test('a Dependabot that has been silent for 60 days stops the release, as an empty list would read as all up to date', () => {
  const merged = (days) => ({ number: 1, title: 'x', state: 'MERGED', createdAt: ago(days) })
  assert.deepEqual(silence([merged(200), merged(59)], NOW), [])
  assert.match(silence([merged(61)], NOW)[0], /no pull request in 60 days/)
  assert.equal(silence([], NOW).length, 1)
})

test('the check of the updates reads the pull requests from the file it is given', () => {
  assert.deepEqual(parseUpdateOptions(['--pulls', 'updates.json']), { pulls: 'updates.json' })
  assert.throws(() => parseUpdateOptions([]), /Usage/)
  assert.throws(() => parseUpdateOptions(['--pulls']), /--pulls/)
})
