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

It prints `request <id>`. The API offers the same as `POST /api/tenants/{id}/requests/admin-reinvite`. The tenant must be active: resume a suspended tenant first, or leave this for after the suspension ends.

Nothing happens until operators other than the author approve the request in the API of `ops`, `POST /api/requests/{id}/approve`, as many as `ops_required_approvals` of the environment says. Each of them checks the evidence of step 1 in the ticket first, and rejects the request with a reason, `POST /api/requests/{id}/reject`, when it falls short. "Approving a request" in [dev-tools/README.md](../../dev-tools/README.md#approving-a-request) shows the calls. The CLI never approves. The author cancels a pending request, and every run of the CLI counts as one author, the role of the CLI, so `cli cancel <id>` cancels any pending request that the CLI submitted.

The answers are the same whether the tenant knows the address or not, because an operator sees no data of a tenant. The address is sealed with the platform KEK, which `ops` can encrypt with and cannot decrypt, operators see only its domain, and `worker` erases it once the invitation is sent, or `ops` with a rejection or cancellation. The operator journal records who requested and who approved, and for which tenant, without the address.

### The service tenant

When no operator can log in to `ops`, nobody can approve, so the service tenant `ops-sso` has a break-glass of the CLI that needs no approval:

```bash
cli reinvite-service-admin <address>
```

It reaches the service tenant alone, and only the role of the CLI holds it. The journal records it as `tenant.service_admin_reinvited` under the role of the CLI, and CloudTrail's `RunTask` of the task at that time names who started it. Prove the operator behind the address as step 1 proves a customer, with a second operator reviewing the evidence, since nothing else checks this path. An admin of `ops-sso` gets no session in `ops` before being assigned to the SP `ops`, and `worker` assigns only the first operator, so someone re-invited at a new address first assigns themselves to that SP in the console of `ops-sso`.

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
