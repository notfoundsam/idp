import type { Entitlements, Feature, Overview } from '@idp/api-client'

export type Step = 'service' | 'people' | 'access'

interface StepRule {
  readonly step: Step
  readonly page: 'service-providers' | 'users'
  readonly feature: Feature
  readonly done: (overview: Overview) => boolean
}

const RULES: readonly StepRule[] = [
  { step: 'service', page: 'service-providers', feature: 'CUSTOM_APPS', done: (it) => it.serviceProviders > 0 },
  { step: 'people', page: 'users', feature: 'CONSOLE_USERS', done: (it) => it.users.INVITED + it.users.ACTIVE + it.users.BLOCKED > 1 },
  { step: 'access', page: 'users', feature: 'CONSOLE_USERS', done: (it) => it.accessGiven },
]

/** What a new organisation has to do, in order, of what its plan lets it. Empty once all of it is done. */
export function firstSteps(overview: Overview, entitlements: Entitlements | undefined) {
  const steps = RULES.filter((it) => entitlements?.features.includes(it.feature)).map(({ step, page, done }) => ({ step, page, done: done(overview) }))
  return steps.every((it) => it.done) ? [] : steps
}
