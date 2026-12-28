import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'

// staging proves production only while both roots stay the same Terraform. These lines alone may differ, each by its value.
const DIFFERENCES = {
  'main.tf': [/^ {2}environment = "[a-z]+"$/m, /^ {2}profile = "[a-z]+"$/m],
  'variables.tf': [
    /^ {2}default {5}= "10\.[0-9]+\.0\.0\/16"$/m,
    /^ {2}default {5}= "db\.[a-z0-9.]+"$/m,
    /^ {2}default {5}= "cache\.[a-z0-9.]+"$/m,
    // A number, so the pattern names its variable.
    /(?<=^variable "db_connections_threshold" \{[^}]*)^ {2}default {5}= [0-9]+$/m,
  ],
  'outputs.tf': [],
  'versions.tf': [/^ {4}key {10}= "[a-z]+\/terraform\.tfstate"$/m],
}

const ROOTS = new URL('../terraform/environments/', import.meta.url)

const normalized = (text, patterns) => patterns.reduce((it, pattern) => it.replace(pattern, (line) => `${line.split('=')[0]}= <value>`), text)

for (const [file, patterns] of Object.entries(DIFFERENCES)) {
  test(`the ${file} of staging and production differ in the values of DIFFERENCES alone`, async () => {
    const [staging, production] = await Promise.all(['staging', 'production'].map((root) => readFile(new URL(`${root}/${file}`, ROOTS), 'utf8')))
    for (const pattern of patterns) {
      assert.match(staging, pattern, `staging lost ${pattern}`)
      assert.match(production, pattern, `production lost ${pattern}`)
    }
    assert.equal(normalized(production, patterns), normalized(staging, patterns))
  })
}

test('a change in one root alone is caught', () => {
  const patterns = DIFFERENCES['main.tf']
  const root = 'locals {\n  environment = "staging"\n  profile = "staging"\n}\n'
  assert.equal(normalized(root, patterns), normalized(root.replaceAll('staging', 'production'), patterns))
  assert.notEqual(normalized(root, patterns), normalized(`${root}module "extra" {}\n`, patterns))
})

// The alarms test of modules/alarms takes made-up values, so this is what holds that each alarm watches the resource it names.
const ALARM_INPUTS = [
  'cluster_name = module.cluster.cluster_name',
  'services = merge(module.app.services, { "otel-collector" = module.telemetry.collector_service, "egress-proxy" = module.egress.service })',
  'alb_arn_suffixes = { public = module.network.alb_arn_suffix, ops = module.network.ops_alb_arn_suffix }',
  'target_group_arn_suffixes = module.app.target_group_arn_suffixes',
  'database_cluster_identifier = module.data.database_cluster_identifier',
  'database_instance_identifiers = module.data.database_instance_identifiers',
  'valkey_node_ids = module.valkey.node_ids',
  'database_connections_threshold = var.db_connections_threshold',
]

// terraform fmt aligns the values, so runs of white space count as one.
const inputsMissing = (main) => {
  const alarms = (/^module "alarms" \{$.*?^\}$/ms.exec(main)?.[0] ?? '').replace(/\s+/g, ' ')
  return ALARM_INPUTS.filter((input) => !alarms.includes(` ${input} `))
}

test('each root hands the alarms the resources they watch', async () => {
  for (const root of ['staging', 'production']) {
    assert.deepEqual(inputsMissing(await readFile(new URL(`${root}/main.tf`, ROOTS), 'utf8')), [], `${root} hands the alarms something else`)
  }
})

test('swapped suffixes of the ALBs are caught', async () => {
  const main = await readFile(new URL('staging/main.tf', ROOTS), 'utf8')
  const swapped = main.replace('public = module.network.alb_arn_suffix, ops = module.network.ops_alb_arn_suffix', 'public = module.network.ops_alb_arn_suffix, ops = module.network.alb_arn_suffix')

  assert.deepEqual(inputsMissing(swapped), [ALARM_INPUTS[2]])
})
