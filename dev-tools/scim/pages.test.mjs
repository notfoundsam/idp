import assert from 'node:assert/strict'
import { test } from 'node:test'
import { pages } from './pages.mjs'

const served = async (path, about) => {
  const handle = pages({ product: {}, about: () => ({ kind: 'notes', ...about }), origin: 'https://wiki.idp.test', domain: 'idp.test' })
  return handle({ method: 'GET', url: new URL(path, 'https://wiki.idp.test'), headers: {}, body: '' })
}

test('a page comes with the name and the colour of its product, so a reload shows no other first', async () => {
  const about = { name: 'Time Clock', accent: '#1d4e89' }
  const page = await served('/?tenant=acme', about)
  assert.equal(page.status, 200)
  assert.match(page.content, /<title>Time Clock<\/title>/)
  assert.match(page.content, /<h1 id="product">Time Clock<\/h1>/)
  assert.match((await served('/page.css', about)).content, /--accent: #1d4e89;/)
  for (const path of ['/', '/page.css', '/page.js']) assert.doesNotMatch((await served(path, about)).content, /\{\{/)
})

test('a name stays text, whatever it holds', async () => {
  const { content } = await served('/', { name: `<img src=x> $& "R&D"`, accent: '#17593a' })
  assert.ok(content.includes('<title>&lt;img src=x&gt; $&amp; &quot;R&amp;D&quot;</title>'))
  assert.ok(!content.includes('<img'))
})
