// Every product of the catalog that this service plays, each with its host, its data and its behaviour. The catalog says which there are:
// `product-ids` of compose writes them down, also when dev-tools/product.sh added one, and none of this needs a restart.
import { closeSync, fstatSync, mkdirSync, openSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { KINDS } from './apps.mjs'
import { keyOf, tokenFor } from './idp.mjs'
import { pages } from './pages.mjs'
import { people } from './people.mjs'
import { product, Refused } from './product.mjs'
import { tokenCheck } from './token.mjs'

const SAVE_AFTER_MS = 300
export const MAX_DELAY_MS = 60_000
const DEFAULTS = { kind: 'notes', accent: '#17593a', patch: true, delayMs: 0 }
/** The products of the seed, which nobody configures. */
const OF_SEED = { Expenses: { kind: 'expenses' }, 'Time Clock': { kind: 'clock', accent: '#1d4e89' } }

/** The host label of a product, as `LocalProducts.hostOf` of `worker` counts it. */
export const hostOf = (name) =>
  name
    .toLowerCase()
    .split(/[^a-z0-9]+/)
    .filter((it) => it !== '')
    .join('-')

export const phraseOf = (name) => `local key of the product ${name}`

export function settingsOf(wanted, known = DEFAULTS) {
  const settings = { ...known, ...wanted }
  if (!/^#[0-9a-f]{6}$/i.test(settings.accent)) throw new Refused('The accent is a colour such as #17593a')
  if (!KINDS.includes(settings.kind)) throw new Refused(`A product is one of ${KINDS.join(', ')}`)
  if (typeof settings.patch !== 'boolean') throw new Refused('patch is true or false')
  if (!Number.isInteger(settings.delayMs) || settings.delayMs < 0 || settings.delayMs > MAX_DELAY_MS) throw new Refused(`The delay is 0 to ${MAX_DELAY_MS} ms`)
  return { kind: settings.kind, accent: settings.accent, patch: settings.patch, delayMs: settings.delayMs }
}

/** `folder` holds `ids.json` and, below `state`, a file of data for each product. */
export function products({ folder, domain, idp, saml, serves }) {
  const file = join(folder, 'ids.json')
  const state = join(folder, 'state')
  const running = new Map()
  let readAt
  let catalog = []

  async function keysOf(origin) {
    const answer = await idp(origin, '/api/product/keys')
    if (answer.status !== 200) throw new Error(`The IdP answered ${answer.status}`)
    return JSON.parse(answer.text)
  }

  /** Without a catalog there is no product yet: `product-ids` runs once `worker` is up. One it is still writing waits for the next call. */
  function known() {
    let opened
    try {
      opened = openSync(file)
      const changed = fstatSync(opened).mtimeMs
      if (changed === readAt) return catalog
      const all = JSON.parse(readFileSync(opened, 'utf8')) ?? []
      catalog = all
        .map((it) => ({ id: it.id, name: it.name, host: hostOf(it.name), entityId: it.entityId, scimUrl: it.scimUrl }))
        .filter((it) => it.entityId === `https://${it.host}.${domain}/saml` && it.scimUrl === `http://scim:8080/${it.host}/scim/v2`)
      readAt = changed
    } catch (error) {
      if (error.code !== 'ENOENT' && !(error instanceof SyntaxError)) throw error
    } finally {
      if (opened !== undefined) closeSync(opened)
    }
    return catalog
  }

  /** What was kept for a product of the same name in a database that was reset since belongs to tenants that are gone. */
  function stored({ id, host }) {
    try {
      const kept = JSON.parse(readFileSync(join(state, `${host}.json`), 'utf8'))
      return kept.id === id ? kept : {}
    } catch {
      return {}
    }
  }

  function start(entry) {
    const { id, name, host, entityId, scimUrl } = entry
    const origin = `https://${host}.${domain}`
    const kept = stored(entry)
    let settings = settingsOf(kept.settings, { ...DEFAULTS, ...(Object.hasOwn(OF_SEED, name) ? OF_SEED[name] : {}) })
    let saving

    function save() {
      clearTimeout(saving)
      saving = undefined
      mkdirSync(state, { recursive: true })
      const target = join(state, `${host}.json`)
      writeFileSync(`${target}.new`, JSON.stringify({ id, settings, tenants: played.snapshot() }))
      renameSync(`${target}.new`, target)
    }

    const key = keyOf(phraseOf(name))
    const played = product({
      sp: { entityId, acs: `${origin}/acs` },
      tenantOf: tokenCheck({ audience: scimUrl, serves, keysOf }),
      idp,
      token: async (tenant) => tokenFor(key, id, tenant),
      saml,
      settings: () => settings,
      tenants: kept.tenants,
      changed: () => {
        saving ??= setTimeout(save, SAVE_AFTER_MS)
      },
    })
    return {
      ...played,
      id,
      name,
      host,
      page: pages({ product: played, about: () => ({ name, kind: settings.kind, accent: settings.accent }), origin, domain }),
      configure(wanted) {
        settings = settingsOf(wanted, settings)
        save()
      },
      fill: (tenant, count) => played.hire(`https://${tenant}.${domain}`, people(count, `${tenant}.test`)),
      flush: () => saving !== undefined && save(),
      describe: () => ({ name, url: origin, ...settings, users: Object.fromEntries(played.counts()) }),
    }
  }

  function at(host) {
    const entry = known().find((it) => it.host === host)
    if (entry === undefined) return undefined
    if (running.get(host)?.id !== entry.id) running.set(host, start(entry))
    return running.get(host)
  }

  return {
    at,
    all: () => known().map((it) => at(it.host)),
    flush: () => running.forEach((it) => it.flush()),
    /** The routes of Traefik, which asks for them again and again, so a new product is reachable without a restart. */
    routes() {
      const hosts = known().map((it) => it.host)
      if (hosts.length === 0) return {}
      const router = (host) => [`product-${host}`, { rule: `Host(\`${host}.${domain}\`)`, priority: 100, service: 'products', entryPoints: ['websecure'], tls: {} }]
      return {
        http: {
          routers: Object.fromEntries(hosts.map(router)),
          services: { products: { loadBalancer: { servers: [{ url: 'http://scim:8080' }] } } },
        },
      }
    },
  }
}
