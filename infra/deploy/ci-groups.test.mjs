import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'

const read = (path) => readFile(new URL(`../../${path}`, import.meta.url), 'utf8')

const modulesOf = (settings) => [...settings.match(/^include\(\n([\s\S]*?)^\)/m)[1].matchAll(/"([^"]+)"/g)].map((it) => it[1])

const groupsOf = (workflow) =>
  Object.fromEntries([...workflow.matchAll(/^ +- group: (\S+)\n +tasks: (.+)$/gm)].map(([, group, tasks]) => [group, tasks.split(' ')]))

// Modules without tests count too: they get their first one without a change to any file that runs the job infra.
function violations(settings, workflow) {
  const modules = modulesOf(settings)
  const tasks = Object.values(groupsOf(workflow)).flat()
  const grouped = tasks.filter((it) => it.endsWith(':test')).map((it) => it.slice(0, -':test'.length))
  return [
    ...modules.filter((it) => !grouped.includes(it)).map((it) => `${it} is in no group`),
    ...modules.filter((it) => grouped.filter((other) => other === it).length > 1).map((it) => `${it} is in more than one group`),
    ...grouped.filter((it) => !modules.includes(it)).map((it) => `${it} is no module`),
  ]
}

const SETTINGS = 'rootProject.name = "idp"\n\ninclude(\n    ":app",\n    ":modules:audit",\n)\n'
const workflow = (...groups) => groups.map((tasks, index) => `          - group: g${index}\n            tasks: ${tasks}\n`).join('')

test('every module of the backend is in exactly one group of backend-tests', async () => {
  assert.deepEqual(violations(await read('backend/settings.gradle.kts'), await read('.github/workflows/ci.yml')), [])
})

test('the groups also run what check needs beside the tests, so the job backend takes it from the cache', async () => {
  const tasks = Object.values(groupsOf(await read('.github/workflows/ci.yml'))).flat()
  assert.equal(tasks.filter((it) => it === 'ktlintCheck').length, 1)
})

test('a module in one group passes, with other tasks beside it', () => {
  assert.deepEqual(violations(SETTINGS, workflow(':app:test', ':modules:audit:test ktlintCheck')), [])
})

test('a module without a group fails', () => {
  assert.deepEqual(violations(SETTINGS, workflow(':app:test ktlintCheck')), [':modules:audit is in no group'])
})

test('a module in two groups fails', () => {
  assert.deepEqual(violations(SETTINGS, workflow(':app:test', ':modules:audit:test :app:test')), [':app is in more than one group'])
})

test('a group with a module that does not exist fails', () => {
  assert.deepEqual(violations(SETTINGS, workflow(':app:test :modules:audit:test', ':audit:test')), [':audit is no module'])
})
