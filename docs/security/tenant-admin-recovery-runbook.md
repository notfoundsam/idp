# Recovering a tenant that lost its admin

Use this when a customer has no working tenant admin: the only admin lost every factor, left the company, or never accepted the first invitation before it expired. Any other user goes to their tenant admin, who resets the factors.

This request hands a tenant to whoever holds the address. Nothing inside the system can check that person, so the check below is the whole protection. Recommend every customer to keep two admins, so this runbook is never needed.

## 1. Prove the customer outside the system

Do not act on an email alone, and do not trust a phone number or an address given in the request.

1. Find the signed contract and the contacts named in it, not those in the request.
2. Call a contact back on a number from the contract or from a public source of the company.
3. Have that contact confirm in writing who the new admin is and at which address.
4. Record the evidence in the support ticket. The operator who approves the request in step 2 reviews it there first.

Refuse if a contact cannot be reached, if the request is urgent and asks to skip a step, or if the address is not on a domain of the customer. A refused request goes to the security contact as a possible takeover.

## 2. Request the re-invite and have it approved

```bash
cli request-reinvite <tenant-id> <address>
```

Submit it inside the working hours of `ops`, by default 10:00 to 15:00 on weekdays in the zone of the environment: outside them the CLI and the UI refuse with the next opening. It prints `request <id>`. The operator UI at `https://ops.<domain>` offers the same on the page of the tenant, and the API as `POST /api/tenants/{id}/requests/admin-reinvite`. The tenant must be active: resume a suspended tenant first, or leave this for after the suspension ends.

Nothing happens until approvers other than the author approve the request on its page in the operator UI, or with `POST /api/requests/{id}/approve`, as many as `ops_required_approvals` of the environment says, inside the working hours as well. Each of them checks the evidence of step 1 in the ticket first, and rejects the request with a reason when it falls short. The last approval schedules the re-invite: `worker` sends it `ops_change_delay` later, 24 hours by default, unless any active operator vetoes it with a reason first. Every operator and the security address get a mail when it is scheduled, vetoed, sent or failed. A request whose approvals went void or whose tenant is no longer active by then fails, and is submitted again. "Approving a request" in [dev-tools/README.md](../../dev-tools/README.md#approving-a-request) shows the calls. The CLI never approves. The author can cancel a pending request, and `cli cancel <id>` cancels any pending request that a run of the CLI submitted. A scheduled request is only vetoed.

The answers are the same whether the tenant knows the address or not, because an operator sees no data of a tenant. The address is sealed with the platform KEK, which `ops` can encrypt with and cannot decrypt, operators see only its domain, and `worker` erases it once the invitation is sent or the request fails, or `ops` with a rejection, a cancellation or a veto. The operator journal records who requested, who approved and who vetoed, and for which tenant, without the address.

### No operator can approve

Approvals need `ops_required_approvals` approvers besides the author, so when fewer than N+1 approvers can log in to `ops`, nothing gets approved, operator changes included. The CLI has a break-glass for operators and approvers that needs no approval and acts at once:

```bash
cli operators
cli break-glass-add <display-name> <email>
cli break-glass-reenrol <operator-id>
cli break-glass-grant-approver <operator-id>
```

`break-glass-add` invites a new operator while fewer than N+1 operators are active or hold a live invitation. `break-glass-reenrol` puts an operator who lost every passkey, or whose invitation expired, back to invited while fewer than N+1 operators other than that one are active, which is exactly when no operator change could re-enrol them: their passkeys go and their sessions end, and an approver keeps the flag. An expired invitation it renews also needs fewer than N+1 operators active or holding a live invitation, as `break-glass-add` would. `break-glass-grant-approver` makes an active or invited operator an approver while fewer than N+1 approvers are active or hold a live invitation, and never past `ops_max_approvers`, so once enough operators can log in again it gives them back their approvers. The break-glass ignores the working hours and acts without a delay.

An operator who lost every passkey stays active, and an approver who lost them stays an approver, so with N+1 active operators of whom two lost theirs, or N+1 approvers of whom two lost theirs, neither the CLI nor an operator change gets anywhere. Then run the one-off task `cli` with `OPS_REQUIRED_APPROVALS` raised to the number of active operators in its `containerOverrides` environment, and `OPS_MAX_APPROVERS` to at least one more, without which the CLI does not start, re-enrol one operator or approver who lost their passkeys, and repeat without the override once that one enrolled again, until an operator change can do the rest. Use the override for `break-glass-reenrol` alone, never for `break-glass-grant-approver`, which would pass the cap with it. Record the override in the ticket, since the journal shows only the re-enrolment.

Either way `worker` mails a one-time enrolment link to the address of the operator, valid for 72 hours, so whoever ran the CLI never sees it, and the operator enrols a passkey from it on the VPN. Only the role of the CLI holds `operators.break_glass`, and the operator journal records `operator.break_glass_added`, `operator.break_glass_reenrolled` or `operator.break_glass_approver_granted` under the IAM identity that ran it. Every run also mails an alert to every active operator and to the security address, so tell the security contact before the run and name the ticket. Prove the person behind the address as step 1 proves a customer, with a second person reviewing the evidence, since nothing else checks this path. Once N+1 operators can log in, and for a grant N+1 approvers, the CLI refuses, and operators are added, re-enrolled, removed, made approvers and revoked only through operator changes in the operator UI, which take effect `ops_change_delay` after their last approval unless an operator vetoes them, see [ADR-013](../adr/013-operator-accounts.md) and [ADR-014](../adr/014-hardened-operator-approvals.md).

## 3. What happens in the tenant

`worker` handles the event:

| The address | Result |
|---|---|
| Belongs to nobody | A new user is invited as `TENANT_ADMIN` |
| Belongs to a user who has not accepted | The invitation is replaced by a new one, and the role becomes `TENANT_ADMIN` |
| Belongs to an active or blocked user | That user goes back to invited as `TENANT_ADMIN`. Every factor goes, all sessions end, and waiting recovery links stop working |

The invitation lives for 72 hours. After accepting, the admin sets a password and enrolls a second factor, which a tenant cannot relax for this role. The journal of the tenant shows `user.reinvited` as a system action, or `user.created` for a new user, together with `session.revoked_for_user`.

The old admin stays in the tenant under another address. The new admin should review the users and block or remove that account.

## 4. Close the ticket

1. Confirm with the customer that the new admin logged in.
2. Tell the customer to review the journal and add a second admin.
3. If nobody accepted within 72 hours, go back to step 1. An invitation that expired is not a reason to skip the check.
