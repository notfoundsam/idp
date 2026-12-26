// Ships the code of the canary of modules/canary, see docs/release.md: Terraform creates the function with code that only throws and
// ignores its code afterwards.
import { execFile } from 'node:child_process'
import { cp, mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { parseArgs, promisify } from 'node:util'
import { readConfig } from './config.mjs'
import { aws } from './s3.mjs'

// What the handler imports and reads. The AWS SDK comes with the Lambda runtime.
const SOURCES = ['canary.mjs', 'smoke-sso.mjs', 'saml.mjs', 'smoke-sp-metadata.xml', 'package.json']
// What makes pnpm install the versions of the lockfile, from the one registry, and nothing else.
const INSTALL = ['pnpm-lock.yaml', 'pnpm-workspace.yaml', '.npmrc']
const ZIP = 'canary.zip'

async function execute(command, args, options) {
  await promisify(execFile)(command, args, { ...options, maxBuffer: 16 * 1024 * 1024 })
}

async function bundle(dir, exec) {
  for (const file of [...SOURCES, ...INSTALL]) await cp(join(import.meta.dirname, file), join(dir, file))
  // The node_modules of symlinks that pnpm makes by default does not survive a zip.
  await exec('corepack', ['pnpm', '--config.node-linker=hoisted', 'install', '--prod', '--frozen-lockfile'], { cwd: dir })
  await exec('zip', ['-r', '-X', '-q', ZIP, ...SOURCES, 'node_modules'], { cwd: dir })
  return join(dir, ZIP)
}

async function withBundle(exec, use) {
  const dir = await mkdtemp(join(tmpdir(), 'idp-canary-'))
  try {
    await use(await bundle(dir, exec))
  } finally {
    await rm(dir, { recursive: true, force: true })
  }
}

export async function release(functionName, { run = aws, exec = execute } = {}) {
  await withBundle(exec, async (zip) => {
    await run(['lambda', 'update-function-code', '--function-name', functionName, '--zip-file', `fileb://${zip}`])
    // The update runs on after the call, and may still fail.
    await run(['lambda', 'wait', 'function-updated-v2', '--function-name', functionName])
  })
}

export function parseOptions(args) {
  const { values } = parseArgs({ args, options: { config: { type: 'string' }, bundle: { type: 'string' } } })
  if (!values.config === !values.bundle) throw new Error('Usage: node release-canary.mjs --config <settings> | --bundle <zip to write>')
  return values
}

if (import.meta.main) {
  const options = parseOptions(process.argv.slice(2))
  // CI builds the zip with the real pnpm and zip and touches nothing in AWS.
  if (options.bundle) {
    await withBundle(execute, (zip) => cp(zip, options.bundle))
  } else {
    const config = await readConfig(options.config)
    await release(config.canary.function)
    console.log(`${config.canary.function} runs the code of this release`)
  }
}
