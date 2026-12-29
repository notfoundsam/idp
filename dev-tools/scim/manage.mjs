// What dev-tools/product.sh runs in the container of `scim`: `key <name>` prints the public key of a product, any other call goes to the
// service as JSON, `<method> <path> [<body>]`.
import { createPublicKey } from 'node:crypto'
import { keyOf } from './idp.mjs'
import { hostOf, phraseOf } from './products.mjs'

function show({ name, url, kind, accent, patch, delayMs, users }) {
  const behaviour = [kind, `accent ${accent}`, patch ? 'PATCH' : 'no PATCH', ...(delayMs > 0 ? [`answers after ${delayMs} ms`] : [])]
  const people = Object.entries(users).map(([tenant, count]) => `  ${count} at ${tenant}`)
  console.log([`${name}  ${url}`, `  ${behaviour.join(', ')}`, ...(people.length > 0 ? people : ['  no users yet'])].join('\n'))
}

const [command, target, body] = process.argv.slice(2)
if (command === 'key') console.log(createPublicKey(keyOf(phraseOf(target)).key).export({ type: 'spki', format: 'der' }).toString('base64'))
else if (command === 'host') console.log(hostOf(target))
else {
  const response = await fetch(`http://127.0.0.1:8080/local${target}`, {
    method: command,
    headers: { Authorization: `Bearer ${process.env.SCIM_TOKEN ?? 'local-scim-token'}` },
    body,
  })
  const answer = await response.text()
  if (response.ok) [JSON.parse(answer)].flat().forEach(show)
  else {
    console.error(JSON.parse(answer).detail)
    process.exitCode = 1
  }
}
