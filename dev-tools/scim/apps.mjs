// What people do in a product once they signed in. `entries` are those of one tenant, the newest first, each with the ID of its account.
import { randomUUID } from 'node:crypto'

const MAX_ENTRIES = 1000
const MAX_TEXT = 200
const MAX_AMOUNT = 100_000

/** What somebody typed wrong, in words for them. */
export class Mistake extends Error {}

function textOf(raw) {
  const text = `${raw ?? ''}`.trim()
  if (text === '' || text.length > MAX_TEXT) throw new Mistake(`Write 1 to ${MAX_TEXT} characters`)
  return text
}

/** In cents, since a sum of fractions drifts. */
function centsOf(raw) {
  const amount = `${raw ?? ''}`.trim()
  if (!/^\d{1,6}(\.\d{1,2})?$/.test(amount) || Number(amount) <= 0 || Number(amount) > MAX_AMOUNT) throw new Mistake('The amount is a number such as 12.50')
  return Math.round(Number(amount) * 100)
}

const lastOf = (entries, who) => entries.find((it) => it.who === who)

const APPS = {
  clock: {
    make: (entries, who) => ({ what: lastOf(entries, who)?.what === 'in' ? 'out' : 'in' }),
    view: (entries, who) => ({
      entries: entries.filter((it) => it.who === who),
      inside: [...new Set(entries.map((it) => it.who))].filter((it) => lastOf(entries, it).what === 'in').length,
    }),
  },
  expenses: {
    make: (_, __, { amount, text }) => ({ cents: centsOf(amount), text: textOf(text) }),
    view: (entries, who) => {
      const own = entries.filter((it) => it.who === who)
      return { entries: own, totalCents: own.reduce((sum, it) => sum + it.cents, 0) }
    },
  },
  notes: {
    make: (_, __, { text }) => ({ text: textOf(text) }),
    view: (entries) => ({ entries }),
  },
}

export const KINDS = Object.keys(APPS)

export function enter(kind, entries, who, input, at) {
  entries.unshift({ id: randomUUID(), who, at, ...APPS[kind].make(entries, who, input) })
  entries.length = Math.min(entries.length, MAX_ENTRIES)
}

/** What [who] sees of the product: their own entries, or those of everybody where people write for each other. */
export const viewOf = (kind, entries, who) => APPS[kind].view(entries, who)
