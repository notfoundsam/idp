const EVERY_MS = 1000

const $ = (id) => document.getElementById(id)
/** The IdP leads back to the host alone, so the page remembers whose it showed. */
const tenant = new URLSearchParams(location.search).get('tenant') || localStorage.getItem('tenant') || 'acme'
localStorage.setItem('tenant', tenant)

/** Text goes in as text alone: an address or a name comes from whoever typed it. */
function element(tag, { text, className, ...attributes } = {}, ...children) {
  const made = document.createElement(tag)
  if (text !== undefined) made.textContent = text
  if (className) made.className = className
  for (const [name, value] of Object.entries(attributes)) made.setAttribute(name, value)
  made.append(...children)
  return made
}

function say(message) {
  $('message').textContent = message ?? ''
  $('message').hidden = !message
}

async function ask(path, body) {
  const options = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ tenant, ...body }) }
  const response = await fetch(path, options)
  const answer = await response.json().catch(() => ({}))
  if (!response.ok) throw new Error(answer.error ?? `The product answered ${response.status}`)
  return answer
}

async function act(control, path, body) {
  control.disabled = true
  try {
    await ask(path, body)
    say()
    return true
  } catch (error) {
    say(error.message)
    return false
  } finally {
    control.disabled = false
    // A failure here shows at the next turn of `watch`.
    await refresh().catch(() => undefined)
  }
}

function accountRow(account, fresh) {
  const letGo = element('button', { type: 'button', text: 'Let go' })
  letGo.addEventListener('click', () => act(letGo, '/users/removal', { id: account.id }))
  return element(
    'tr',
    { className: [account.active ? '' : 'inactive', fresh ? 'fresh' : ''].join(' ').trim() },
    element('td', { text: account.login }),
    element('td', { text: account.name ?? '' }),
    element('td', { text: account.active ? 'Active' : 'Inactive', className: account.active ? 'active' : 'access' }),
    element('td', { text: account.subject ? 'Yes' : 'Not yet', ...(account.subject ? { title: `Known there as ${account.subject}` } : {}) }),
    element('td', { text: account.source ?? '' }),
    element('td', {}, ...(account.active ? [letGo] : [])),
  )
}

function eventItem(event, fresh) {
  const status = event.status === undefined ? [] : [' ', element('span', { className: event.status === null || event.status >= 400 ? 'status bad' : 'status', text: event.status ?? 'no answer' })]
  const item = element(
    'li',
    { className: fresh ? 'fresh' : '' },
    element('time', { datetime: event.at, text: new Date(event.at).toLocaleTimeString() }),
    ' ',
    element('strong', { text: event.title }),
    event.who ? ` ${event.who}` : '',
    ...status,
    ...(event.says ? [element('p', { className: 'muted', text: event.says })] : []),
  )
  if (event.call) {
    const direction = event.kind === 'scim' ? 'From the IdP' : 'To the IdP'
    const details = element('details', {}, element('summary', { text: direction }), element('code', { text: event.call }))
    if (event.body) details.append(element('pre', { text: JSON.stringify(event.body, null, 2) }))
    item.append(details)
  }
  return item
}

const ROWS = 50
const euros = (cents) => new Intl.NumberFormat('en', { style: 'currency', currency: 'EUR' }).format(cents / 100)
const time = (at) => new Date(at).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })

/** What an entry says, by the kind of the product. */
const SAYS = {
  clock: (it) => (it.what === 'in' ? 'Came' : 'Left'),
  expenses: (it) => `${euros(it.cents)}  ${it.text}`,
  notes: (it) => `${it.text}  (${it.by ?? 'somebody who left'})`,
}

let shown = ''
let newest
let accounts = new Map()
let latest = { accounts: [] }
let everybody = false

function renderApp({ product, signedInAs, app }) {
  $('session').textContent = signedInAs ? `Signed in as ${signedInAs}` : 'Nobody is signed in here'
  $('sign-in').hidden = Boolean(signedInAs)
  $('logout').hidden = !signedInAs
  for (const kind of Object.keys(SAYS)) $(kind).hidden = !app || kind !== product.kind
  $('history').hidden = !app
  if (!app) return
  if (product.kind === 'clock') {
    const inside = app.entries[0]?.what === 'in'
    $('clock-now').textContent = inside ? `At work since ${time(app.entries[0].at)}` : 'Not at work'
    $('clock-toggle').textContent = inside ? 'Clock out' : 'Clock in'
    $('clock-team').textContent = `${app.inside} of the company at work now`
  }
  if (product.kind === 'expenses') $('expenses-total').textContent = `${euros(app.totalCents)} handed in`
  $('history-title').textContent = product.kind === 'notes' ? 'Notes of everybody' : 'Your history'
  $('no-entries').hidden = app.entries.length > 0
  $('entries').replaceChildren(
    ...app.entries.map((it) => element('li', {}, element('time', { datetime: it.at, text: time(it.at) }), ' ', element('span', { text: SAYS[product.kind](it) }))),
  )
}

function renderAccounts() {
  const wanted = $('search').value.trim().toLowerCase()
  const found = latest.accounts.filter((it) => `${it.login} ${it.name ?? ''}`.toLowerCase().includes(wanted))
  const rows = everybody ? found : found.slice(0, ROWS)
  const now = new Map(latest.accounts.map((it) => [it.id, JSON.stringify(it)]))
  $('accounts').tBodies[0].replaceChildren(...rows.map((it) => accountRow(it, newest !== undefined && accounts.has(it.id) && accounts.get(it.id) !== now.get(it.id))))
  $('count').textContent = `${found.length} of ${latest.accounts.length}`
  $('more').hidden = rows.length === found.length
  accounts = now
}

function renderUsers(state) {
  latest = state
  $('console').href = state.console
  $('empty').hidden = state.accounts.length > 0
  $('listed').hidden = state.accounts.length === 0
  const strangers = state.accounts.filter((it) => !it.subject).length
  $('strangers').hidden = strangers === 0
  $('strangers-text').textContent = state.bringing
    ? `${state.bringing.done} of ${state.bringing.total} are there.`
    : `${strangers} users have an account here alone. The IdP takes them over by their email or username, and mails an invitation to whom it does not know.`
  $('bring').textContent = `Bring all ${strangers} into the IdP`
  $('bring').disabled = Boolean(state.bringing)
  renderAccounts()
}

function renderInside(state) {
  if (document.activeElement !== $('fault')) $('fault').value = state.fault
  // Only new events are added, so the details somebody opened stay open. A smaller number means that the product was emptied.
  const last = state.events[0]?.id ?? 0
  if (newest === undefined || last < newest) $('events').replaceChildren()
  const added = state.events.filter((it) => $('events').childElementCount === 0 || it.id > newest)
  $('events').prepend(...added.map((it) => eventItem(it, newest !== undefined)))
  newest = last
}

function render(state) {
  $('tenants').replaceChildren(...state.tenants.map((it) => element('option', { value: it })))
  renderApp(state)
  renderUsers(state)
  renderInside(state)
  if (!rendered) {
    rendered = true
    open()
  }
}

const PAGES = ['app', 'users', 'inside']
/** Until the first state is here, a page would offer a login to somebody who is signed in. */
let rendered = false
function open() {
  const page = PAGES.find((it) => `#${it}` === location.hash) ?? 'app'
  // Not the ID of the link, or the browser would scroll past the header.
  for (const it of PAGES) $(`page-${it}`).hidden = !rendered || it !== page
  for (const link of document.querySelectorAll('nav a')) {
    if (link.hash === `#${page}`) link.setAttribute('aria-current', 'page')
    else link.removeAttribute('aria-current')
  }
}

async function refresh() {
  const state = await ask(`/state?tenant=${encodeURIComponent(tenant)}`)
  const text = JSON.stringify(state)
  if (text === shown) return
  shown = text
  render(state)
}

$('tenant').value = tenant
$('shown').textContent = tenant
$('sign-in').href = `/login?tenant=${encodeURIComponent(tenant)}`
$('choose').addEventListener('submit', (event) => {
  event.preventDefault()
  location.assign(`/?tenant=${encodeURIComponent($('tenant').value.trim())}${location.hash}`)
})
$('add').addEventListener('submit', async (event) => {
  event.preventDefault()
  if (await act(event.submitter, '/users', { login: $('login').value, name: $('name').value })) $('add').reset()
})
$('clock-toggle').addEventListener('click', () => act($('clock-toggle'), '/entries', {}))
$('expense').addEventListener('submit', async (event) => {
  event.preventDefault()
  if (await act(event.submitter, '/entries', { text: $('expense-text').value, amount: $('expense-amount').value })) $('expense').reset()
})
$('note').addEventListener('submit', async (event) => {
  event.preventDefault()
  if (await act(event.submitter, '/entries', { text: $('note-text').value })) $('note').reset()
})
$('bring').addEventListener('click', () => {
  if (confirm(`${$('bring').textContent}? Everybody new there gets a mail.`)) void act($('bring'), '/users/bring', {})
})
$('search').addEventListener('input', renderAccounts)
$('more').addEventListener('click', () => {
  everybody = true
  renderAccounts()
})
addEventListener('hashchange', open)
open()
$('fault').addEventListener('change', () => act($('fault'), '/fault', { fault: $('fault').value }))
$('logout').addEventListener('click', () => act($('logout'), '/logout', {}))

/** Safari fails the call under way as soon as the browser leaves for the login, and the page is still there to show it. */
let leaving = false
addEventListener('beforeunload', () => {
  leaving = true
})
addEventListener('pageshow', () => {
  leaving = false
})

async function watch() {
  let lost = false
  for (;;) {
    try {
      await refresh()
      if (lost) say()
      lost = false
    } catch (error) {
      lost = !leaving
      if (lost) say(error.message)
    }
    await new Promise((resolve) => setTimeout(resolve, EVERY_MS))
  }
}
watch()
