import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import { chmod, cp, mkdir, mkdtemp, readdir, readFile, rm, symlink, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { pathToFileURL } from 'node:url'
import { promisify } from 'node:util'
import { config } from './fake-ecs.mjs'
import { fakeIdp } from './fake-idp.mjs'
import { parseOptions, release } from './release-canary.mjs'
import { serviceProviderOf } from './saml.mjs'

const HERE = import.meta.dirname
const FUNCTION = 'idp-test-canary'

async function scratch(t) {
  const dir = await mkdtemp(join(tmpdir(), 'idp-canary-test-'))
  t.after(() => rm(dir, { recursive: true, force: true }))
  return dir
}

// pnpm and zip, which the image of the tests lacks: the install links the packages that are installed here, and zip copies its
// entries to `extracted`, as unzip would give them back. CI builds the bundle with the real ones.
function tools(extracted, { failing } = {}) {
  const calls = []
  const exec = async (command, args, { cwd }) => {
    calls.push({ command, args, cwd, files: (await readdir(cwd)).sort() })
    if (command === failing) throw new Error(`${command} failed`)
    if (command === 'corepack') await symlink(join(HERE, 'node_modules'), join(cwd, 'node_modules'), 'dir')
    if (command === 'zip') {
      const [zip, ...entries] = args.filter((it) => !it.startsWith('-'))
      for (const entry of entries) await cp(join(cwd, entry), join(extracted, entry), { recursive: true })
      await writeFile(join(cwd, zip), 'zip')
    }
  }
  return { calls, exec }
}

function lambda({ failing } = {}) {
  const calls = []
  const run = async (args) => {
    const zip = args.find((it) => it.startsWith('fileb://'))?.slice('fileb://'.length)
    calls.push({ args, zip, held: zip !== undefined && existsSync(zip) })
    if (args[1] === failing) throw new Error(`aws lambda ${failing} failed`)
    return '{}'
  }
  return { calls, run }
}

test('the zip holds the handler with what it imports and reads, and the canary signs in from it', async (t) => {
  const extracted = await scratch(t)
  const { calls, exec } = tools(extracted)

  await release(FUNCTION, { run: lambda().run, exec })

  const [install, zip] = calls
  assert.deepEqual([install.command, ...install.args], ['corepack', 'pnpm', '--config.node-linker=hoisted', 'install', '--prod', '--frozen-lockfile'])
  assert.deepEqual(install.files, ['.npmrc', 'canary.mjs', 'package.json', 'pnpm-lock.yaml', 'pnpm-workspace.yaml', 'saml.mjs', 'smoke-sp-metadata.xml', 'smoke-sso.mjs'])
  assert.deepEqual(
    [zip.command, ...zip.args],
    ['zip', '-r', '-X', '-q', 'canary.zip', 'canary.mjs', 'smoke-sso.mjs', 'saml.mjs', 'smoke-sp-metadata.xml', 'package.json', 'node_modules'],
  )
  assert.equal(zip.cwd, install.cwd)
  assert.ok(!install.cwd.startsWith(HERE), 'the install changes the checkout')
  assert.ok(!existsSync(install.cwd), 'the copy is left behind')

  assert.deepEqual((await readdir(extracted)).sort(), ['canary.mjs', 'node_modules', 'package.json', 'saml.mjs', 'smoke-sp-metadata.xml', 'smoke-sso.mjs'])

  const { canary } = await import(pathToFileURL(join(extracted, 'canary.mjs')))
  const user = { login: 'canary@release-smoke.test', password: 'correct-password', totpSecret: 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP' }
  const sp = serviceProviderOf(readFileSync(join(extracted, 'smoke-sp-metadata.xml'), 'utf8'))
  const now = () => Date.parse('2026-11-10T00:00:10Z')
  const idp = fakeIdp({ host: 'release-smoke.idp.test', sp, user, now })
  await canary({
    env: { CANARY_HOST: 'release-smoke.idp.test', CANARY_LOGIN_SECRET: 'test/canary/login' },
    secrets: { read: async () => JSON.stringify(user) },
    fetch: idp.fetch,
    now,
    log: () => {},
  })()
  assert.match(idp.state.calls.at(-1), /^GET \/saml\/resume\//)
})

test('the zip updates the function and the release waits until the update is through', async (t) => {
  const { calls, run } = lambda()

  await release(FUNCTION, { run, exec: tools(await scratch(t)).exec })

  assert.deepEqual(
    calls.map((it) => it.args),
    [
      ['lambda', 'update-function-code', '--function-name', FUNCTION, '--zip-file', `fileb://${calls[0].zip}`],
      ['lambda', 'wait', 'function-updated-v2', '--function-name', FUNCTION],
    ],
  )
  assert.ok(calls[0].held, 'the zip is gone before the upload')
})

test('a failed install or zip fails before the function is touched', async (t) => {
  for (const failing of ['corepack', 'zip']) {
    const { calls, exec } = tools(await scratch(t), { failing })
    const aws = lambda()

    await assert.rejects(release(FUNCTION, { run: aws.run, exec }), new RegExp(`${failing} failed`))

    assert.deepEqual(aws.calls, [])
    assert.ok(!existsSync(calls[0].cwd), 'the copy is left behind')
  }
})

test('a failed update or a failed wait fails the release', async (t) => {
  for (const [failing, count] of [
    ['update-function-code', 1],
    ['wait', 2],
  ]) {
    const { calls, exec } = tools(await scratch(t))
    const aws = lambda({ failing })

    await assert.rejects(release(FUNCTION, { run: aws.run, exec }), new RegExp(`${failing} failed`))

    assert.equal(aws.calls.length, count)
    assert.ok(!existsSync(calls[0].cwd), 'the copy is left behind')
  }
})

test('the script ships to the function of the settings and exits non-zero when the CLI fails', async (t) => {
  const dir = await scratch(t)
  const bin = join(dir, 'bin')
  await mkdir(bin)
  const log = join(dir, 'aws.log')
  const stubs = { corepack: 'mkdir node_modules', zip: ': > canary.zip', aws: `echo "$@" >> '${log}'\nexit \${AWS_EXIT:-0}` }
  for (const [name, body] of Object.entries(stubs)) {
    await writeFile(join(bin, name), `#!/bin/sh\n${body}\n`)
    await chmod(join(bin, name), 0o755)
  }
  const settings = join(dir, 'release-config.json')
  await writeFile(settings, JSON.stringify(config))
  const script = (env) =>
    promisify(execFile)(process.execPath, [join(HERE, 'release-canary.mjs'), '--config', settings], {
      env: { ...process.env, PATH: `${bin}:${process.env.PATH}`, ...env },
    })

  assert.match((await script()).stdout, new RegExp(`${config.canary.function} runs the code`))
  assert.match(await readFile(log, 'utf8'), /^lambda update-function-code --function-name idp-test-canary .*\nlambda wait function-updated-v2 /)

  await assert.rejects(script({ AWS_EXIT: '254' }), (failure) => failure.code !== 0 && /Command failed: aws lambda update-function-code/.test(failure.stderr))
})

test('the script writes the zip for CI without a call to AWS', async (t) => {
  const dir = await scratch(t)
  const stubs = { corepack: 'mkdir node_modules', zip: 'echo zipped > canary.zip', aws: 'exit 1' }
  for (const [name, body] of Object.entries(stubs)) {
    await writeFile(join(dir, name), `#!/bin/sh\n${body}\n`)
    await chmod(join(dir, name), 0o755)
  }
  const zip = join(dir, 'bundle.zip')

  await promisify(execFile)(process.execPath, [join(HERE, 'release-canary.mjs'), '--bundle', zip], {
    env: { ...process.env, PATH: `${dir}:${process.env.PATH}` },
  })

  assert.equal(await readFile(zip, 'utf8'), 'zipped\n')
})

test('options need the settings or the path of a zip, not both', () => {
  assert.deepEqual({ ...parseOptions(['--config', 'c']) }, { config: 'c' })
  assert.deepEqual({ ...parseOptions(['--bundle', 'z']) }, { bundle: 'z' })
  assert.throws(() => parseOptions([]), /Usage/)
  assert.throws(() => parseOptions(['--config', 'c', '--bundle', 'z']), /Usage/)
  assert.throws(() => parseOptions(['--function', 'other']), /Unknown option/)
})
