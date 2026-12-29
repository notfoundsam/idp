const EVERY_MS = 1000

const $ = (id) => document.getElementById(id)
const tenant = new URLSearchParams(location.search).get('tenant') || 'acme'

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
  const button = element('button', { type: 'button', text: 'Let go' })
  button.addEventListener('click', () => act(button, '/users/removal', { id: account.id }))
  return element(
    'tr',
    { className: [account.active ? '' : 'inactive', fresh ? 'fresh' : ''].join(' ').trim(), title: account.subject ? `Subject ${account.subject}` : 'Not in the IdP yet' },
    element('td', { text: account.email }),
    element('td', { text: account.name ?? '' }),
    element('td', { text: account.active ? 'Active' : 'Inactive', className: account.active ? 'active' : 'access' }),
    element('td', { text: account.source ?? '' }),
    element('td', {}, ...(account.active ? [button] : [])),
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
  )
  if (event.call) {
    const direction = event.kind === 'scim' ? 'From the IdP' : 'To the IdP'
    const details = element('details', {}, element('summary', { text: direction }), element('code', { text: event.call }))
    if (event.body) details.append(element('pre', { text: JSON.stringify(event.body, null, 2) }))
    item.append(details)
  }
  return item
}

let shown = ''
let newest
let accounts = new Map()

function render(state) {
  $('product').textContent = document.title = state.product.name
  document.documentElement.style.setProperty('--accent', state.product.accent)
  $('tenants').replaceChildren(...state.tenants.map((it) => element('option', { value: it })))
  $('session').textContent = state.signedInAs ? `Signed in as ${state.signedInAs}` : 'Nobody is signed in here'
  $('console').href = state.console
  $('login').hidden = Boolean(state.signedInAs)
  $('logout').hidden = !state.signedInAs
  if (document.activeElement !== $('fault')) $('fault').value = state.fault

  const now = new Map(state.accounts.map((it) => [it.id, JSON.stringify(it)]))
  $('accounts').tBodies[0].replaceChildren(...state.accounts.map((it) => accountRow(it, newest !== undefined && accounts.get(it.id) !== now.get(it.id))))
  $('accounts').hidden = state.accounts.length === 0
  $('empty').hidden = state.accounts.length > 0
  accounts = now

  // Only new events are added, so the details somebody opened stay open. A smaller number means that the product was emptied.
  const latest = state.events[0]?.id ?? 0
  if (newest === undefined || latest < newest) $('events').replaceChildren()
  const added = state.events.filter((it) => $('events').childElementCount === 0 || it.id > newest)
  $('events').prepend(...added.map((it) => eventItem(it, newest !== undefined)))
  newest = latest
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
$('login').href = `/login?tenant=${encodeURIComponent(tenant)}`
$('choose').addEventListener('submit', (event) => {
  event.preventDefault()
  location.assign(`/?tenant=${encodeURIComponent($('tenant').value.trim())}`)
})
$('add').addEventListener('submit', async (event) => {
  event.preventDefault()
  if (await act(event.submitter, '/users', { email: $('email').value, name: $('name').value })) $('add').reset()
})
$('fault').addEventListener('change', () => act($('fault'), '/fault', { fault: $('fault').value }))
$('logout').addEventListener('click', () => act($('logout'), '/logout', {}))

async function watch() {
  let lost = false
  for (;;) {
    try {
      await refresh()
      if (lost) say()
      lost = false
    } catch (error) {
      lost = true
      say(error.message)
    }
    await new Promise((resolve) => setTimeout(resolve, EVERY_MS))
  }
}
watch()
