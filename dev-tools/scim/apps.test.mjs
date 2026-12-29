import assert from 'node:assert/strict'
import { test } from 'node:test'
import { enter, KINDS, Mistake, viewOf } from './apps.mjs'

const at = (minute) => `2026-12-29T09:${String(minute).padStart(2, '0')}:00.000Z`

test('a time clock goes in and out in turn for each person, and counts who is at work', () => {
  const entries = []
  enter('clock', entries, 'ada', {}, at(0))
  enter('clock', entries, 'bob', {}, at(1))
  assert.equal(viewOf('clock', entries, 'ada').inside, 2)
  enter('clock', entries, 'ada', {}, at(2))
  const { entries: own, inside } = viewOf('clock', entries, 'ada')
  assert.deepEqual(own.map((it) => it.what), ['out', 'in'])
  assert.equal(inside, 1)
})

test('expenses add up in cents, for whoever handed them in', () => {
  const entries = []
  for (const amount of ['0.10', '0.20', '100000']) enter('expenses', entries, 'ada', { amount, text: ' Taxi ' }, at(0))
  enter('expenses', entries, 'bob', { amount: '7', text: 'Tea' }, at(1))
  const { entries: own, totalCents } = viewOf('expenses', entries, 'ada')
  assert.equal(totalCents, 10_000_030)
  assert.equal(own[0].text, 'Taxi')
  assert.equal(viewOf('expenses', entries, 'eve').totalCents, 0)
})

test('what makes no sense is refused in words and kept nowhere', () => {
  const entries = []
  for (const amount of ['', '0', '-1', '1.234', '1e3', '100001', 'NaN', undefined]) {
    assert.throws(() => enter('expenses', entries, 'ada', { amount, text: 'Taxi' }, at(0)), Mistake, `${amount}`)
  }
  for (const text of ['', '  ', 'x'.repeat(201), undefined]) assert.throws(() => enter('notes', entries, 'ada', { text }, at(0)), Mistake)
  assert.deepEqual(entries, [])
})

test('everybody reads the notes, and only the newest thousand are kept', () => {
  const entries = []
  for (let i = 0; i < 1005; i++) enter('notes', entries, i % 2 ? 'ada' : 'bob', { text: `Note ${i}` }, at(0))
  const { entries: all } = viewOf('notes', entries, 'eve')
  assert.equal(all.length, 1000)
  assert.equal(all[0].text, 'Note 1004')
  assert.deepEqual(KINDS, ['clock', 'expenses', 'notes'])
})
