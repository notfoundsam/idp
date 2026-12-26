// The handler of the canary, a Lambda that signs in to the synthetic tenant from outside as the release smoke test does. A failed
// login throws, which Lambda counts in its metric Errors.
import { readFile } from 'node:fs/promises'
import { DEFAULT_SP, parseLogin, smoke } from './smoke-sso.mjs'

const USER_AGENT = 'idp-canary'

// The Lambda runtime ships the SDK and package.json does not, so it is imported only here.
async function secretsManager() {
  const { SecretsManagerClient, GetSecretValueCommand } = await import('@aws-sdk/client-secrets-manager')
  const client = new SecretsManagerClient({})
  return { read: async (id) => (await client.send(new GetSecretValueCommand({ SecretId: id }))).SecretString }
}

const required = (env, name) => {
  if (!env[name]) throw new Error(`${name} is not set`)
  return env[name]
}

export function canary({ env = process.env, secrets, fetch, now, wait, log = console.log } = {}) {
  return async () => {
    let step = 'the configuration'
    try {
      const host = required(env, 'CANARY_HOST')
      const secret = required(env, 'CANARY_LOGIN_SECRET')
      step = 'the login secret'
      const login = parseLogin(await (secrets ?? (await secretsManager())).read(secret), `The secret ${secret}`)
      const send = fetch ?? globalThis.fetch
      // A request that times out or finds no server does not say which one it was.
      const traced = (url, init) => {
        step = `${init.method} ${new URL(url).pathname}`
        return send(url, init)
      }
      const spMetadata = await readFile(DEFAULT_SP, 'utf8')
      await smoke({ host, login, spMetadata, fetch: traced, now, wait, userAgent: USER_AGENT, log })
    } catch (failure) {
      log(`FAIL at ${step}: ${failure.message}`)
      throw failure
    }
  }
}

export const handler = canary()
