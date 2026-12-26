import { readFile } from 'node:fs/promises'
import { parseArgs } from 'node:util'

const DAY = 86_400_000

// The update time frames of docs/security/dependencies.md: a pull request of Dependabot is merged, or closed with a reason, by then.
export const UPDATE_DEADLINES = { major: 90, other: 30 }
export const LONGEST_SILENCE = 60

// Dependabot names both versions in the title. A title without them gets the shorter time frame.
function kindOf(title) {
  const versions = / from v?(\d+)\S* to v?(\d+)/.exec(title ?? '')
  return versions !== null && versions[1] !== versions[2] ? 'major' : 'other'
}

// The pull requests of `gh pr list --app dependabot --state all --json number,title,state,createdAt`.
export function overdueUpdates(pulls, now) {
  return pulls
    .filter((it) => it.state === 'OPEN')
    .map((pull) => {
      const kind = kindOf(pull.title)
      const created = Date.parse(pull.createdAt ?? '')
      return { pull, kind, due: Number.isNaN(created) ? -Infinity : created + UPDATE_DEADLINES[kind] * DAY }
    })
    .filter((it) => it.due <= now)
    .map(({ pull, kind, due }) => {
      const date = Number.isFinite(due) ? new Date(due).toISOString().slice(0, 10) : 'unknown'
      return `#${pull.number} ${pull.title} (${kind === 'major' ? 'major' : 'minor or patch'}), due ${date}`
    })
}

// With this many dependencies some update comes every few weeks, so a long silence means that Dependabot does not run.
export function silence(pulls, now) {
  if (pulls.some((it) => now - Date.parse(it.createdAt ?? '') < LONGEST_SILENCE * DAY)) return []
  return [`Dependabot opened no pull request in ${LONGEST_SILENCE} days, see its log under Insights, Dependency graph, Dependabot`]
}

export function parseOptions(argv) {
  const { values } = parseArgs({ args: argv, options: { pulls: { type: 'string' } } })
  if (!values.pulls) throw new Error('Usage: node updates.mjs --pulls <gh pr list json>')
  return { pulls: values.pulls }
}

if (import.meta.main) {
  const options = parseOptions(process.argv.slice(2))
  const pulls = JSON.parse(await readFile(options.pulls, 'utf8'))
  const now = Date.now()
  const problems = [...silence(pulls, now), ...overdueUpdates(pulls, now)]
  for (const line of problems) console.error(process.env.GITHUB_ACTIONS === 'true' ? `::error title=Updates::${line}` : `FAIL ${line}`)
  if (problems.length > 0) process.exitCode = 1
  else console.log('No dependency update is past its time frame')
}
