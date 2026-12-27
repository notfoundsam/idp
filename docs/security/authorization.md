# Authorization

Who may call which function, reach which data and read which field. A new message, response or role changes the tables below in the same pull request.

## Where it is enforced

- **Functions:** `SecurityDecorator` on the bus, on the server, before the transaction. A `*SecurityConfig` maps every message of its audience to a permission and every role to its permissions. A message without an entry is refused, `null` makes it public, and every public message is listed in `ArchitectureRules.publicMessages`. A refusal answers `403` and is audited as `access.denied`. A request without a session of the tenant answers `401`.
- **Features:** a message marked `@RequiresFeature` also needs that feature in the tenant's entitlements, its plan plus the features the operator granted. `SecurityDecorator` checks it after the role, so only a caller who may send the message learns that the plan lacks it, and before the login age, so a stale session of a tenant without the feature is not sent to log in again for nothing. A refusal answers `403` with `feature_required` and the feature, and is audited as `access.feature_required`. Every message of `admin` carries the marker or is listed with its reason in `ArchitectureRules.freeAdminMessages`, the `adminfeatures` rule. Free on every plan: reading users, SPs, keys, the policy, the journal and the entitlements, taking the admin role away, block and unblock, MFA reset, re-sending an invitation, ending sessions, erasure, revoking users from an SP, removing an SP, resetting the policy and rotating the signing key. A downgrade never weakens a control: taking access away is free like every other protective action, and assigning, registering and making admins stay paid. A downgrade deletes nothing: a policy saved under a former plan keeps applying, stricter or weaker, until an admin resets it. `TenantFilter` binds the entitlements for a request of `app` only: in `worker`, `migrator` and `ops` a marked message is refused. Each `app` instance caches the tenant with its entitlements for `idp.tenants.cache-ttl`, 30 seconds, and nothing evicts it, so a plan change, a grant or a revocation takes effect within that time, as a suspension does.
- **Approvers:** approving a tenant request or an operator change needs the approver flag of the operator on top of the permission. A flag is data, not a role, so `operators` checks it on the operator's row, held until the commit. Any other operator gets `403` with `approver_required`, audited as `access.approver_required`. Only an approval of an active approver made after its sessions last ended and after it became an approver counts, at the approval and when `worker` applies a scheduled change, see [ADR-014](../adr/014-hardened-operator-approvals.md).
- **Working hours:** submitting and approving tenant requests and operator changes, in the UI and the CLI, need the window of `idp.ops.working-hours`, by default 10:00 to 15:00, Monday to Friday, in one zone. The handler calls `WorkingHours.ensureOpen` before anything else and answers `409` with `outside_working_hours` and the next opening. Rejecting, cancelling, vetoing, suspending, resuming, offboarding, the own passkeys, the login and the break-glass work at any hour. The `workinghours` rule of `ArchitectureRules` lists every operator command as gated or, with its reason, in `anyHourOperatorCommands`.
- **Login age:** a message marked `RequiresFreshAuthentication` needs a login at most 10 minutes old, otherwise it answers `403` with `reauthentication_required`, see [sessions.md](sessions.md).
- **Data:** the tenant comes from the host, and every query runs under the database role and `search_path` of that tenant's schema. Ownership inside a tenant is checked by the handler.
- **Fields:** a controller returns only types of its audience, built field by field, and the `audienceresponses` rule of `ArchitectureRules` refuses a context type in a response, in a field of one or in a request. A service decrypts only the fields it is asked for. A request that names an unknown field answers `400`.

## Subjects

| Subject | Recognised by | Deployable |
|---|---|---|
| Anonymous | No session cookie, or one that resolves to no live session of the tenant | `app` |
| `USER` | A live session in the tenant's schema. The role is read from the user on every request | `app` |
| `TENANT_ADMIN` | The same, with the admin role | `app` |
| `PRODUCT` | A JWT that the backend of one of our products signed for this tenant with its own key, on `/api/product/*` alone | `app` |
| `DIRECTORY` | A token that an admin of the tenant created, not revoked and not ended, on `/api/scim/*` alone | `app` |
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
| `admin` | `admin.service_providers` | `TENANT_ADMIN` | List, read, register from a metadata file and remove SPs, save their settings, list, assign and revoke their users | Registering an SP, assigning users and removing an SP need a login at most 10 minutes old, saving settings that and the current `If-Match`. Registering and configuring an SP need `CUSTOM_APPS`, assigning users `CONSOLE_USERS`. Revoking users and removing an SP are free, so a tenant on any plan takes access away from an SP it no longer trusts. The SP of a product takes users like any other, and its settings and removal answer `409` |
| `admin` | `admin.groups` | `TENANT_ADMIN` | List, read, create, rename and delete groups of users, add and remove members, let groups into an SP and out | Adding members and letting a group in give access, so they need `GROUPS` and a login at most 10 minutes old. Creating and renaming need `GROUPS`. Reading, removing members, unassigning and deleting are free, and deleting needs a login at most 10 minutes old. A group the directory manages refuses all but letting it in and out with `409` |
| `admin` | `admin.directory` | `TENANT_ADMIN` | Read the tokens of the directory and how many users and groups it manages, create and revoke tokens, disconnect the directory. Upload a file of users, read what it would do or did, start and stop the import | Creating needs `DIRECTORY_IMPORT` and a login at most 10 minutes old. Reading, revoking and disconnecting are free, and disconnecting needs such a login too. Uploading a file and starting an import need `DIRECTORY_IMPORT` and such a login, reading and stopping one are free. An import creates only the role `USER`, blocks nobody and leaves managed users and groups alone |
| `admin` | `admin.signing_keys` | `TENANT_ADMIN` | List the SAML signing keys, start and complete a rotation | Completing needs a login at most 10 minutes old |
| `admin` | `admin.audit` | `TENANT_ADMIN` | Read the journal of the tenant, whole or about one target | |
| `admin` | `admin.entitlements` | `TENANT_ADMIN` | Read the plan, features and limits of the tenant with the count of its invited and active users, and the sales contact of the platform | Free, so the console hides what the plan lacks. It hides only: every paid message is checked on the bus |
| `product` | `product.users` | `PRODUCT` | Give a person access to the calling product, creating the user when there is none, and take it away | The tenant holds the product and it runs, otherwise `403 product_not_enabled`. No feature of the plan is needed, the user limit holds. A user who is there keeps name, role and status |
| `scim` | `scim.provision` | `DIRECTORY` | Find, create, change and delete users and groups over SCIM | `DIRECTORY_IMPORT`, asked before the bus. Creates only the role `USER`. Changes no role, not the address of an admin, and never blocks the last one. Undoes no block by an admin. Groups an admin made are not reached |
| `operator` | `tenants.read` | `Operator`, `OperatorCli` | Read a tenant, list and read requests | Newest first, at most 100 besides every scheduled one, which stays listed while it can be vetoed |
| `operator` | `tenants.manage` | `Operator`, `OperatorCli` | Request a new tenant and the re-invite of an admin, cancel a request, suspend, resume, offboard, cancel offboarding | Requesting only inside the working hours. Only the author cancels, while the request is pending, and any run of the CLI cancels a request that the CLI submitted. A re-invite only for an active tenant. No fresh login, like every operator action: the CLI has none |
| `operator` | `tenants.entitlements` | `Operator`, `OperatorCli` | Request a plan, grants, limit overrides and, over the API, products for a tenant, the whole target state | Only inside the working hours, only an active or suspended tenant, one pending request per tenant |
| `operator` | `tenants.approve` | `Operator` | Approve and reject a request | Never by its author, each operator once. Approving needs the approver flag and the working hours, rejecting neither, and a scheduled request is no longer rejected. The N-th distinct approval, `idp.ops.required-approvals`, applies the request, counting only active approvers, or schedules a re-invite, which `worker` applies `idp.ops.change-delay` later after counting again; a rejection needs a reason. The CLI never holds this permission |
| `operator` | `tenants.veto` | `Operator` | Veto a scheduled re-invite | Any active operator, at any hour, until `worker` applies the request. Needs a reason of 1 to 500 characters, kept in the request alone; the request is then final and its contact erased. The CLI never holds this permission |
| `operator` | public | anyone | Passkey login, enrolment from a mailed link | The login answers only an `ACTIVE` operator, enrolment only a live token of an `INVITED` one |
| `operator` | `operators.read` | `Operator`, `OperatorCli` | List operators, list and read operator changes | |
| `operator` | `operators.request` | `Operator` | Submit an operator change to add, re-enrol or remove an operator, make one an approver or take the flag away, cancel one | Submitting only inside the working hours, an addition only with an email in `idp.ops.operator-email-domains`. Only the author cancels, while the change is pending. One pending or scheduled change per target, and one grant of the flag at a time. The CLI never holds this permission |
| `operator` | `operators.approve` | `Operator` | Approve and reject an operator change | Never by its author or its target, each operator once. Approving needs the approver flag and the working hours, rejecting neither, and a scheduled change is no longer rejected. The N-th distinct approval, counting only active approvers, schedules the change, which `worker` applies `idp.ops.change-delay` later after checking every rule again. Making an operator an approver needs every other active approver but the author, and at least N, and is refused past `idp.ops.max-approvers` or within `idp.ops.approver-grant-cooldown` of the last grant. A rejection needs a reason. The CLI never holds this permission |
| `operator` | `operators.veto` | `Operator` | Veto a scheduled operator change | Any active operator but its target, at any hour, until `worker` applies the change. Needs a reason of 1 to 500 characters, kept in the change alone; the change is then final. The CLI never holds this permission |
| `operator` | `catalog.read` | `Operator`, `OperatorCli` | List and read the products of the platform and the changes of the catalog | |
| `operator` | `catalog.submit` | `Operator` | Submit a change of the catalog, `REGISTER`, `UPDATE` or `ADD_KEY`, and cancel an own pending one | Submitting inside the working hours. Nothing changes before the approvals and the delay ([ADR-017](../adr/017-product-catalog.md)) |
| `operator` | `catalog.approve` | `Operator` | Approve or reject a change of the catalog | Approving needs the approver flag and the working hours. Never the author. The last approval schedules the change for `idp.ops.change-delay` later |
| `operator` | `catalog.veto` | `Operator` | Veto a scheduled change of the catalog | Any active operator at any hour, until `worker` applies it. Needs a reason, kept in the change alone |
| `operator` | `catalog.protect` | `Operator` | Suspend a product for every tenant, revoke a key of a product | At once, at any hour and without approvals, since both only take access away. Alerts every active operator and the security address |
| `operator` | `operators.own_passkeys` | `Operator` | List, add and remove the own passkeys | Adding needs a login at most 10 minutes old. The last passkey cannot be removed |
| `operator` | `operators.break_glass` | `OperatorCli` | Add or re-enrol an operator, or make one an approver, without approvals | The API never holds this role. Refused once N+1 operators are active or hold a live invitation, a re-enrolment once N+1 operators other than its target are active, and the renewal of an expired invitation also where an addition would be refused. Making an approver is refused once N+1 approvers are active or hold a live invitation, or `idp.ops.max-approvers` operators not removed are approvers. An addition needs an email in `idp.ops.operator-email-domains`. Every run mails an alert to the operators and the security address |
| SAML | none, outside the bus | anyone | AuthnRequest, resume, metadata | A Response goes only to a user assigned to the SP, directly or through a group, checked after the login |

Domain rules stand on top of permissions: the last active admin of a tenant cannot step down, be blocked or be erased, and MFA of `TENANT_ADMIN` cannot be switched off. No tenant is special to the platform: operators are accounts of `ops`, not users of a tenant. Who is an operator or an approver, and who administers a tenant after a re-invite, changes only after a delay in which any active operator but the target vetoes the change, and every step is mailed to the operators and the security address, see [ADR-014](../adr/014-hardened-operator-approvals.md).

A tenant comes into being, changes its entitlements and gets a new first admin only through a request that operators other than its author approve, see [ADR-012](../adr/012-operator-requests-and-approvals.md). The CLI names its author by the AWS identity that starts it, so a person with that AWS access and an operator login can submit through the CLI and approve through the API under two names. This risk is accepted, because AWS access already reaches the database credentials of `ops`.

## Data

| Subject | Reaches | Does not reach |
|---|---|---|
| Anonymous | The flow bound to their browser, the user named by a valid one-time token | Anything else |
| `USER` | Their own factors and sessions. A message of `account` names no user, the handler takes the one of the session | Other users: a passkey or a session of someone else reads as missing |
| `TENANT_ADMIN` | Every user of the tenant, themselves too, the policy, the groups, the SPs and their assignments, the signing keys, the journal of the tenant, its plan, features and limits with the count of invited and active users | Users and SPs of other tenants read as missing, a session of another tenant counts as none, and a list of users that names one of another tenant assigns nobody |
| `Operator`, `OperatorCli` | `platform` only, under `ops_runtime`, with the plan, grants and limit overrides of each tenant, the requests with their approvals, the operators with their emails and the operator changes. An operator reaches only their own passkeys | Tenant schemas, customer data and the ciphertext of a contact |
| An SP | The NameID and the attributes released to it, for its assigned users | Everyone else and every attribute not released |
| `PRODUCT` | Its own Service Provider in the tenant its token names, the subject and status of the users it names | Users it does not know the address of, other services, other tenants |
| `DIRECTORY` | The users of its tenant by address, external ID or ID, the list of those it manages, and the groups it manages | Services, sessions, factors, roles, the journal, users it deleted, other tenants |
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
| SP assignments | No | On the card, with the SP name and EntityID and the way in, directly or through which groups. The users of an SP by ID, role and status, never by email | Never |
| Groups of users | No | Name, description, SPs and the members by ID, role and status, never by email. On the card of a user the names | Never |
| Token of a directory | No | Its name, dates and last use. The value once, when created | Never |
| SP: EntityID, name, endpoints, certificate fingerprints, settings | No | Yes, with whether it is a product and whether it is stopped. The file name of the uploaded metadata is never read | Never |
| SAML signing keys | No | Status, certificate fingerprint and dates. The private key never | Never |
| Audit records about a user | No | On the card the newest 20: time, action, actor type and ID, and the name of a product or directory token. The IP and the details stay out | The operator journal only |
| Audit journal of the tenant | No | Every record: time, action, actor type and ID, the name of a product or directory token, target, IP and details. A record whose actor was erased keeps the fact without the IP and the details | Never. The operator journal only |
| Policy | No | Yes | Never |
| Tenant | No | No | Name, status, provisioning step, offboarding date |
| Tenant request | No | No | Kind, status, author, tenant, company name, customer reference, subdomain, the entitlements at the submit and the target, the domain of the contact, the approvals with N, the decision and the reason of a rejection, the time a scheduled re-invite takes effect, its veto with the reason and the reason it failed |
| Plan, features, limits | No | Through `GET /api/admin/entitlements`: the plan, the features it gives with the grants, every limit, the count of invited and active users and the sales contact of the platform | Through `GET /api/tenants/{id}` and `cli tenant`: the plan, the grants, the overrides and the effective features and limits |
| Products of a tenant | No | As the SPs marked as products | Id, name and state, `PENDING`, `READY` or `CONFLICT`, through `GET /api/tenants/{id}` |

The journal shows the IP and the details, because finding out who did what from where is what an admin reads it for, and the tenant is the controller of that data. Neither names anyone but the actor, see `AuditRecord`. The card leaves them out, since it is a summary that every look at a user opens.
