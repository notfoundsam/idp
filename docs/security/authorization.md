# Authorization

Who may call which function, reach which data and read which field. A new message, response or role changes the tables below in the same pull request.

## Where it is enforced

- **Functions:** `SecurityDecorator` on the bus, on the server, before the transaction. A `*SecurityConfig` maps every message of its audience to a permission and every role to its permissions. A message without an entry is refused, `null` makes it public, and every public message is listed in `ArchitectureRules.publicMessages`. A refusal answers `403` and is audited as `access.denied`. A request without a session of the tenant answers `401`.
- **Features:** a message marked `@RequiresFeature` also needs that feature in the tenant's entitlements, its plan plus the features the operator granted. `SecurityDecorator` checks it after the role, so only a caller who may send the message learns that the plan lacks it, and before the login age, so a stale session of a tenant without the feature is not sent to log in again for nothing. A refusal answers `403` with `feature_required` and the feature, and is audited as `access.feature_required`. Every message of `admin` carries the marker or is listed with its reason in `ArchitectureRules.freeAdminMessages`, the `adminfeatures` rule. Free on every plan: reading users, SPs, keys, the policy, the journal and the entitlements, taking the admin role away, block and unblock, MFA reset, re-sending an invitation, ending sessions, erasure, revoking users from an SP, removing an SP, resetting the policy and rotating the signing key. A downgrade never weakens a control: taking access away is free like every other protective action, and assigning, registering and making admins stay paid. A downgrade deletes nothing: a policy saved under a former plan keeps applying, stricter or weaker, until an admin resets it. `TenantFilter` binds the entitlements for a request of `app` only: in `worker`, `migrator` and `ops` a marked message is refused. Each `app` instance caches the tenant with its entitlements for `idp.tenants.cache-ttl`, 30 seconds, and nothing evicts it, so a plan change, a grant or a revocation takes effect within that time, as a suspension does.
- **Login age:** a message marked `RequiresFreshAuthentication` needs a login at most 10 minutes old, otherwise it answers `403` with `reauthentication_required`, see [sessions.md](sessions.md).
- **Data:** the tenant comes from the host, and every query runs under the database role and `search_path` of that tenant's schema. Ownership inside a tenant is checked by the handler.
- **Fields:** a controller returns only types of its audience, built field by field, and the `audienceresponses` rule of `ArchitectureRules` refuses a context type in a response, in a field of one or in a request. A service decrypts only the fields it is asked for. A request that names an unknown field answers `400`.

## Subjects

| Subject | Recognised by | Deployable |
|---|---|---|
| Anonymous | No session cookie, or one that resolves to no live session of the tenant | `app` |
| `USER` | A live session in the tenant's schema. The role is read from the user on every request | `app` |
| `TENANT_ADMIN` | The same, with the admin role | `app` |
| `Operator` | A live session of `ops`, opened with a passkey of an `ACTIVE` operator. The row is read on every request | `ops` |
| `OperatorCli` | The caller IAM lets start the one-off container | `ops` CLI |
| System | `worker` and `migrator`, which call services without the bus | `worker`, `migrator` |

## Functions

| Audience | Permission | Roles | Messages | Extra condition |
|---|---|---|---|---|
| `login` | public | anyone | Flows and their steps, accepting an invitation, password reset, confirming an email change | The flow decides the next step, a one-time token stands in for a principal |
| `login` | `email.change` | `USER`, `TENANT_ADMIN` | Ask to change the own email | Login at most 10 minutes old |
| `account` | `account.own` | `USER`, `TENANT_ADMIN` | Factors, password, sessions of the own account | Changing a factor and ending other sessions need a login at most 10 minutes old, a password change the current password |
| `account` | public | anyone | Logout | Acts only on the session of the request |
| `admin` | `admin.users` | `TENANT_ADMIN` | Search by the whole email, the user card, invite, resend the invitation, change the role, block, unblock, erase, reset MFA, end the sessions of a user or of the whole tenant | Inviting, changing a role, erasing and resetting MFA need a login at most 10 minutes old. Inviting and making a user an admin need `CONSOLE_USERS`, taking the admin role away is free. Inviting and unblocking stop at the user limit with `409 user_limit_reached`, see `limits.md` |
| `admin` | `admin.policy` | `TENANT_ADMIN` | Read, save and reset the policy to the defaults | Saving and resetting need a login at most 10 minutes old and the current `If-Match`. Saving needs `CUSTOM_POLICY`, resetting is free |
| `admin` | `admin.service_providers` | `TENANT_ADMIN` | List, read, register from a metadata file and remove SPs, save their settings, list, assign and revoke their users | Registering an SP, assigning users and removing an SP need a login at most 10 minutes old, saving settings that and the current `If-Match`. Registering and configuring an SP need `CUSTOM_APPS`, assigning users `CONSOLE_USERS`. Revoking users and removing an SP are free, so a tenant on any plan takes access away from an SP it no longer trusts |
| `admin` | `admin.signing_keys` | `TENANT_ADMIN` | List the SAML signing keys, start and complete a rotation | Completing needs a login at most 10 minutes old |
| `admin` | `admin.audit` | `TENANT_ADMIN` | Read the journal of the tenant, whole or about one target | |
| `admin` | `admin.entitlements` | `TENANT_ADMIN` | Read the plan, features and limits of the tenant with the count of its invited and active users, and the sales contact of the platform | Free, so the console hides what the plan lacks. It hides only: every paid message is checked on the bus |
| `operator` | `tenants.read` | `Operator`, `OperatorCli` | Read a tenant, list and read requests | At most 100 requests, newest first |
| `operator` | `tenants.manage` | `Operator`, `OperatorCli` | Request a new tenant and the re-invite of an admin, cancel a request, suspend, resume, offboard, cancel offboarding | Only the author cancels, while the request is pending, and any run of the CLI cancels a request that the CLI submitted. A re-invite only for an active tenant. No fresh login, like every operator action: the CLI has none |
| `operator` | `tenants.entitlements` | `Operator`, `OperatorCli` | Request a plan, grants and limit overrides for a tenant, the whole target state | Only an active or suspended tenant, one pending request per tenant |
| `operator` | `tenants.approve` | `Operator` | Approve and reject a request | Never by its author, each operator once. The N-th distinct approval, `idp.ops.required-approvals`, applies the request, counting only operators still active, or schedules a re-invite, which `worker` applies `idp.ops.change-delay` later; a rejection needs a reason. The CLI never holds this permission |
| `operator` | `tenants.veto` | `Operator` | Veto a scheduled re-invite | Any active operator, at any hour, until `worker` applies the request. Needs a reason of 1 to 500 characters, kept in the request alone; the request is then final and its contact erased. The CLI never holds this permission |
| `operator` | public | anyone | Passkey login, enrolment from a mailed link | The login answers only an `ACTIVE` operator, enrolment only a live token of an `INVITED` one |
| `operator` | `operators.read` | `Operator`, `OperatorCli` | List operators, list and read operator changes | |
| `operator` | `operators.request` | `Operator` | Submit an operator change to add, re-enrol or remove an operator, cancel one | Only the author cancels, while the change is pending. One pending change per target. The CLI never holds this permission |
| `operator` | `operators.approve` | `Operator` | Approve and reject an operator change | Never by its author or its target, each operator once. The N-th distinct approval applies the change, counting only operators still active, and a rejection needs a reason. The CLI never holds this permission |
| `operator` | `operators.veto` | `Operator` | Veto a scheduled operator change | Any active operator but its target, at any hour, until `worker` applies the change. Needs a reason of 1 to 500 characters, kept in the change alone; the change is then final. The CLI never holds this permission |
| `operator` | `operators.own_passkeys` | `Operator` | List, add and remove the own passkeys | Adding needs a login at most 10 minutes old. The last passkey cannot be removed |
| `operator` | `operators.break_glass` | `OperatorCli` | Add or re-enrol an operator without approvals | The API never holds this role. Refused once N+1 operators are active or hold a live invitation, a re-enrolment once N+1 operators other than its target are active, and the renewal of an expired invitation also where an addition would be refused |
| SAML | none, outside the bus | anyone | AuthnRequest, resume, metadata | A Response goes only to a user assigned to the SP, checked after the login |

Domain rules stand on top of permissions: the last active admin of a tenant cannot step down, be blocked or be erased, and MFA of `TENANT_ADMIN` cannot be switched off. No tenant is special to the platform: operators are accounts of `ops`, not users of a tenant.

A tenant comes into being, changes its entitlements and gets a new first admin only through a request that operators other than its author approve, see [ADR-012](../adr/012-operator-requests-and-approvals.md). The CLI names its author by the AWS identity that starts it, so a person with that AWS access and an operator login can submit through the CLI and approve through the API under two names. This risk is accepted, because AWS access already reaches the database credentials of `ops`.

## Data

| Subject | Reaches | Does not reach |
|---|---|---|
| Anonymous | The flow bound to their browser, the user named by a valid one-time token | Anything else |
| `USER` | Their own factors and sessions. A message of `account` names no user, the handler takes the one of the session | Other users: a passkey or a session of someone else reads as missing |
| `TENANT_ADMIN` | Every user of the tenant, themselves too, the policy, the SPs and their assignments, the signing keys, the journal of the tenant, its plan, features and limits with the count of invited and active users | Users and SPs of other tenants read as missing, a session of another tenant counts as none, and a list of users that names one of another tenant assigns nobody |
| `Operator`, `OperatorCli` | `platform` only, under `ops_runtime`, with the plan, grants and limit overrides of each tenant, the requests with their approvals, the operators with their emails and the operator changes. An operator reaches only their own passkeys | Tenant schemas, customer data and the ciphertext of a contact |
| An SP | The NameID and the attributes released to it, for its assigned users | Everyone else and every attribute not released |
| System | One tenant per transaction, under the role of its job | |

## Fields

| Field | The user themselves | `TENANT_ADMIN` | Operator |
|---|---|---|---|
| Email | Yes, on the sessions page | On the card, and as a search term that must match whole. Never in a list | Never. The contact of a request only as its domain, `***@<domain>`, until it is erased |
| Name | No API yet | On the card | Never |
| Phone | No API yet | Never | Never |
| Role, status | Their own role, on the sessions page, so the console shows the admin pages only to an admin | On the card and in a search hit | Never |
| Password hash, TOTP secret, recovery codes, passkey keys | The TOTP secret and recovery codes once, when issued. Passkeys as ID, dates and backup state | Never. MFA can only be reset | Never |
| Sessions: IP, User-Agent, times | Their own | Never listed, only ended | Never |
| SP assignments | No | On the card, with the SP name and EntityID. The users of an SP by ID, role and status, never by email | Never |
| SP: EntityID, name, endpoints, certificate fingerprints, settings | No | Yes. The file name of the uploaded metadata is never read | Never |
| SAML signing keys | No | Status, certificate fingerprint and dates. The private key never | Never |
| Audit records about a user | No | On the card the newest 20: time, action, actor type and ID. The IP and the details stay out | The operator journal only |
| Audit journal of the tenant | No | Every record: time, action, actor type and ID, target, IP and details. A record whose actor was erased keeps the fact without the IP and the details | Never. The operator journal only |
| Policy | No | Yes | Never |
| Tenant | No | No | Name, status, provisioning step, offboarding date |
| Tenant request | No | No | Kind, status, author, tenant, company name, customer reference, subdomain, the entitlements at the submit and the target, the domain of the contact, the approvals with N, the decision and the reason of a rejection |
| Plan, features, limits | No | Through `GET /api/admin/entitlements`: the plan, the features it gives with the grants, every limit, the count of invited and active users and the sales contact of the platform | Through `GET /api/tenants/{id}` and `cli tenant`: the plan, the grants, the overrides and the effective features and limits |

The journal shows the IP and the details, because finding out who did what from where is what an admin reads it for, and the tenant is the controller of that data. Neither names anyone but the actor, see `AuditRecord`. The card leaves them out, since it is a summary that every look at a user opens.
