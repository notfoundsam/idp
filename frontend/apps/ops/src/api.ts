import { ApiError, type ClientOptions, type OpsClient, type OpsSession } from '@idp/api-client'
import { registerPasskey, signInWithPasskey } from '@idp/ui'

const LABEL_LENGTH = 80

const labelOf = (label: string) => {
  const trimmed = label.trim().slice(0, LABEL_LENGTH)
  return trimmed === '' ? null : trimmed
}

/**
 * The passkey ceremonies of `ops` over the client [connect] makes, with the credentials of the browser, or none where it has no
 * passkeys. Every call that meets an ended session tells the listeners of [onSessionEnded], so the page shows the login whichever call
 * met it.
 */
export function createOps(
  connect: (hooks: Pick<ClientOptions, 'onUnauthorized'>) => OpsClient,
  credentials: CredentialsContainer | null,
) {
  const ended = new Set<() => void>()
  const client = connect({
    onUnauthorized: () => {
      for (const listener of ended) listener()
    },
  })

  function passkeys(): CredentialsContainer {
    if (credentials === null) throw new PasskeysUnsupported()
    return credentials
  }

  async function logIn(): Promise<OpsSession> {
    const credentials = passkeys()
    return client.login(await signInWithPasskey(credentials, await client.loginOptions()))
  }

  return {
    client,
    supportsPasskeys: credentials !== null,

    onSessionEnded(listener: () => void): () => void {
      ended.add(listener)
      return () => ended.delete(listener)
    },

    /** Usernameless: the browser offers the passkeys it holds for the host of `ops`. */
    logIn,

    /** The passkey is named after the address of the operator, which the options carry, and labelled with [label] if one is given. */
    async enrol(token: string, label: string): Promise<void> {
      const credentials = passkeys()
      const options = await client.enrolmentOptions(token)
      const attestation = await registerPasskey(credentials, options, options.name)
      await client.enrol({ token, ...attestation, label: labelOf(label) })
    },

    /**
     * A new passkey needs a login at most 10 minutes old, so the operator first answers a login again in the same session, the
     * step-up, and only then creates the passkey. A passkey of another operator logs that one in instead, so nothing is created
     * once the session names someone other than [operatorId].
     */
    async addPasskey(label: string, operatorId: string): Promise<void> {
      const credentials = passkeys()
      if ((await logIn()).id !== operatorId) throw new AnotherOperator()
      const options = await client.ownPasskeyOptions()
      const attestation = await registerPasskey(credentials, options, options.name)
      await client.addOwnPasskey({ ...attestation, label: labelOf(label) })
    },
  }
}

export type Ops = ReturnType<typeof createOps>

export class PasskeysUnsupported extends Error {
  constructor() {
    super('This browser has no passkeys')
    this.name = 'PasskeysUnsupported'
  }
}

/** The step-up answered with a passkey of another operator, whom `ops` logged in in place of the one the page shows. */
export class AnotherOperator extends Error {
  constructor() {
    super('The passkey belongs to another operator')
    this.name = 'AnotherOperator'
  }
}

/** A veto, like a rejection, carries its reason. */
export class MissingReason extends Error {
  constructor() {
    super('A veto needs its reason')
    this.name = 'MissingReason'
  }
}

export type Action = 'load' | 'login' | 'enrol' | 'passkey' | 'decide' | 'veto' | 'veto-change' | 'submit' | 'tenant'

/** What a refusal of 422 means for each action, the rules of `contracts/openapi/ops.yaml`. */
const BROKEN_RULE = new Map<Action, string>([
  ['login', 'This passkey does not log in to ops. Use a passkey of an operator who can log in.'],
  ['enrol', 'This link no longer works. It was used already, or it expired. Ask for a new enrolment.'],
  ['passkey', 'ops refused the passkey: it is registered already, or it is your last one.'],
  ['decide', 'ops refused this: you are its author or its target, you approved it already, or it is decided already.'],
  ['veto', 'ops refused the veto: its reason must have 1 to 500 characters.'],
  ['veto-change', 'ops refused the veto: its reason must have 1 to 500 characters, and the operator a change is about cannot veto it.'],
  ['submit', 'ops refused this request. Check the fields: a value is invalid, taken or not allowed for this plan.'],
  ['tenant', 'ops refused this: the tenant is not in a state that allows it.'],
])

/** What a failed action means to the operator. */
export function problemOf(error: unknown, action: Action): string {
  if (error instanceof PasskeysUnsupported) return 'This browser has no passkeys. Use a browser that supports them.'
  if (error instanceof AnotherOperator) return 'That passkey belongs to another operator, who is now logged in instead. Reload the page.'
  if (error instanceof DOMException) return 'The passkey was not used. Try again.'
  if (error instanceof MissingReason) return 'Give the reason for the veto.'
  if (!(error instanceof ApiError)) return 'ops cannot be reached. Check the connection and try again.'
  if (error.status === 422 && error.error === 'operator_email_domain') {
    return 'ops takes only an email in one of the corporate domains of the company.'
  }
  if (error.status === 409 && error.error === 'outside_working_hours') {
    return 'ops takes requests and approvals only inside the working hours. Try again once they open.'
  }
  if (error.status === 409 && error.error === 'approver_cap_reached') {
    return 'ops has as many approvers as it allows. Revoke an approver first.'
  }
  if (error.status === 409 && error.error === 'approver_cooldown') {
    return 'A new approver joined too recently. ops takes the next one only once the waiting time since the last one ran out.'
  }
  if (error.status === 422) return BROKEN_RULE.get(action) ?? 'ops refused this.'
  if (error.status === 401) return 'The session ended. Try again.'
  if (error.status === 409 && (action === 'veto' || action === 'veto-change')) return 'It is no longer scheduled: it took effect, failed or was vetoed first. Reload the page.'
  if (error.status === 409) return 'Someone changed this first, or it no longer applies. Reload the page and look again.'
  if (error.status === 404) return 'It no longer exists. Reload the page.'
  if (error.status === 400) return 'ops does not take a value of the form. Check it and try again.'
  if (error.status === 403 && error.error === 'reauthentication_required') return 'Log in with your passkey again, then repeat.'
  if (error.status === 403 && error.error === 'approver_required') return 'Only an approver approves. Any operator may reject.'
  if (error.status === 403) return 'ops refused this action. Reload the page and try again.'
  return 'Something went wrong. Try again.'
}
