import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, utimesSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { MAX_PEOPLE, people } from './people.mjs'
import { hostOf, products, settingsOf } from './products.mjs'

const ACME = 'https://acme.idp.test'
const entry = (id, name, host = hostOf(name)) => ({ id, name, entityId: `https://${host}.idp.test/saml`, scimUrl: `http://scim:8080/${host}/scim/v2` })

function environment(t, entries) {
  const folder = mkdtempSync(join(tmpdir(), 'products-'))
  t.after(() => rmSync(folder, { recursive: true }))
  let time = 1_800_000_000
  const write = (content) => {
    writeFileSync(join(folder, 'ids.json'), JSON.stringify(content))
    // Two writes within a tick of the file system would look like one.
    utimesSync(join(folder, 'ids.json'), ++time, time)
  }
  if (entries !== undefined) write(entries)
  return { folder, write, open: () => products({ folder, domain: 'idp.test', serves: () => true }) }
}

test('the catalog decides which products there are, and a new one answers without a restart', (t) => {
  const { write, open } = environment(t)
  const catalog = open()
  assert.deepEqual(catalog.all(), [])
  assert.deepEqual(catalog.routes(), {})

  write([entry('1', 'Expenses')])
  assert.equal(catalog.at('expenses').name, 'Expenses')
  assert.equal(catalog.at('time-clock'), undefined)
  write([entry('1', 'Expenses'), entry('2', 'Time Clock')])
  assert.deepEqual(catalog.all().map((it) => it.host), ['expenses', 'time-clock'])
  assert.equal(catalog.routes().http.routers['product-time-clock'].rule, 'Host(`time-clock.idp.test`)')
})

test('a catalog that is still being written changes nothing yet', (t) => {
  const { folder, write, open } = environment(t, [entry('1', 'Expenses')])
  const catalog = open()
  assert.equal(catalog.all().length, 1)
  for (const partial of ['', '[{"id":']) {
    writeFileSync(join(folder, 'ids.json'), partial)
    assert.equal(catalog.all().length, 1)
  }
  write([])
  assert.deepEqual(catalog.all(), [])
})

test('a product that answers elsewhere is none of ours', (t) => {
  const { open } = environment(t, [entry('1', 'Wiki', 'elsewhere'), { ...entry('2', 'Board'), scimUrl: null }, null].filter(Boolean))
  assert.deepEqual(open().all(), [])
  const empty = environment(t, null)
  assert.deepEqual(empty.open().all(), [])
})

test('data and behaviour outlive a restart, but not a database made anew', (t) => {
  const { folder, write, open } = environment(t, [entry('1', 'Expenses')])
  const before = open()
  before.at('expenses').configure({ accent: '#aa0000', patch: false })
  assert.equal(before.at('expenses').fill('acme', 3), 3)
  before.flush()
  assert.equal(JSON.parse(readFileSync(join(folder, 'state', 'expenses.json'), 'utf8')).id, '1')

  const after = open()
  assert.deepEqual(after.at('expenses').describe(), {
    name: 'Expenses',
    url: 'https://expenses.idp.test',
    kind: 'expenses',
    accent: '#aa0000',
    patch: false,
    delayMs: 0,
    users: { [ACME]: 3 },
  })
  write([entry('9', 'Expenses')])
  assert.deepEqual(after.at('expenses').describe().users, {})
  assert.equal(after.at('expenses').describe().patch, true)
})

test('the few users of one product are among the many of another', () => {
  const [few, many] = [people(5, 'acme.test'), people(200, 'acme.test')]
  assert.deepEqual(many.slice(0, 5), few)
  assert.deepEqual(few[0], { email: 'anna.alvarez@acme.test', name: 'Anna Alvarez' })
  assert.equal(new Set(people(10_000, 'acme.test').map((it) => it.email)).size, MAX_PEOPLE)
})

test('settings that make no sense are refused, and the others stay', () => {
  for (const wrong of [{ kind: 'mail' }, { kind: 'toString' }, { accent: 'red' }, { patch: 'no' }, { delayMs: -1 }, { delayMs: 1.5 }, { delayMs: 60_001 }]) assert.throws(() => settingsOf(wrong))
  assert.deepEqual(settingsOf({ delayMs: 5, other: 1 }), { kind: 'notes', accent: '#17593a', patch: true, delayMs: 5 })
})

test('a host is the name in lower case with hyphens, as worker counts it', () => {
  for (const [name, host] of [['Time Clock', 'time-clock'], ['  R&D  Notes! ', 'r-d-notes'], ['Wiki2', 'wiki2'], ['…', '']]) assert.equal(hostOf(name), host)
})
