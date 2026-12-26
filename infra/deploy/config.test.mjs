import assert from 'node:assert/strict'
import { test } from 'node:test'
import { parseConfig } from './config.mjs'
import { config } from './fake-ecs.mjs'

test('the settings of modules/release name the function of the canary', () => {
  assert.equal(parseConfig(JSON.stringify(config)).canary.function, 'idp-test-canary')
  const { canary, ...without } = config
  for (const settings of [without, { ...config, canary: {} }, { ...config, canary: { function: '' } }, { ...config, canary: { function: ['a'] } }]) {
    assert.throws(() => parseConfig(JSON.stringify(settings)), { message: 'The settings of the release miss canary.function' })
  }
})
