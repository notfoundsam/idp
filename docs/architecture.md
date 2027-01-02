# Architecture

A map of the code: where things live and how a request moves through them. Decisions and their reasons are in `docs/adr/`.

## Modules

| Path | Holds |
|---|---|
| `backend/shared-kernel` | Tenant context and transactions, bus, outbox, scheduling, crypto and KMS adapters, erasure journal, `AuditLog` port, test fixtures |
| `backend/db` | Migrations in `db/platform` and `db/tenant`, generated jOOQ code |
| `backend/healthcheck` | One Java class in the root of each service jar, which the containers run as their health check |
| `backend/modules/<context>` | `tenancy`, `identity`, `authentication`, `federation`, `audit`, `operators`, `catalog`, `outbound`. Each has `domain`, `application/*Service` and `adapters/persistence`. `federation` also has the SAML endpoints in `adapters/saml`, and `outbound` the SCIM client in `adapters/http` |
| `backend/audience/<audience>` | `login`, `account`, `admin`, `product`, `scim`, `operator`: commands, queries, controllers, `*SecurityConfig`, `*ThrottleConfig`, responses |
| `backend/{app,ops,worker,migrator}` | Deployables, see below |
| `backend/architecture-tests` | ArchUnit rules, the build graph and `tableOwners` |
| `contracts/openapi` | `auth.yaml`, `account.yaml`, `admin.yaml`, `product.yaml` and `scim.yaml` for `app`, `ops.yaml` for `ops` |
| `frontend` | Apps `login`, `console` and `ops`, packages `api-client` with types generated from `contracts/openapi` and `ui` with the design system and the i18n, end-to-end tests in `e2e`, see [Frontend](#frontend) |
| `infra/web` | Security headers of the static files in `security-headers.json`, their types in `content-types.mjs`, the local nginx config rendered from both, the CloudFront Function `spa-rewrite.js` and the routes it shares with nginx in `spa-routes.json` |
| `infra/deploy` | Release scripts that `.github/workflows/deploy.yml` and `rollback.yml` call: the frontend files into S3 with their manifests in `release-assets.mjs`, their pruning in `prune-assets.mjs`, what goes out in `plan-release.mjs` and `changes.mjs`, images in `images.mjs`, revisions in `task-definitions.mjs`, one-off runs and rollouts in `release-tasks.mjs`, the rollback in `rollback.mjs`, the smoke test in `smoke-sso.mjs` and `saml.mjs`, the alarms after it in `alarms.mjs`, the login canary that runs as a Lambda in `canary.mjs` and the release of its code in `release-canary.mjs`, the checks of `docs/security/dependencies.md` in `registries.mjs`, `vulnerabilities.mjs` and `updates.mjs`, the jobs a pull request runs in `ci-jobs.mjs`, and the CodeQL gate of pull requests in `code-scanning.mjs`. A pnpm project of its own, see `docs/release.md` |
| `infra/terraform` | AWS environments, see `infra/terraform/README.md` |
| `infra/db-bootstrap` | The image of the database bootstrap in AWS |
| `infra/otel-collector` | The image of the OpenTelemetry Collector in AWS, see `docs/security/logging.md` |
| `infra/egress-proxy` | The image of the proxy through which `worker` calls the services of tenants in AWS, see `docs/security/communications.md` |
| `dev-tools`, `docker-compose.yml` | Local environment, see `dev-tools/README.md` |

## Deployables

| Deployable | Runs | Database role |
|---|---|---|
| `app` | Audiences `login`, `account`, `admin`, `product`, `scim`, the web filters, the bus with Throttle, SAML endpoints | `app_runtime` |
| `ops` | Audience `operator`, the bus without Throttle, the passkey login of operators, the operator UI packed into `ops.jar`, the operator CLI | `ops_runtime`, `platform` only |
| `worker` | Two `OutboxDispatcher`, scheduled jobs, tenant provisioning and offboarding, mail, the accounts in the services of tenants, key rotation | `worker_runtime`, provisioning as `idp_owner` |
| `migrator` | Migrations, then `ReapplyErasuresJob` after a restore | `idp_owner` |

## A request in `app`

1. **Filters**, in order: `ClientVersionFilter` (`426` for an outdated frontend), `RequestSizeFilter`, `TenantFilter`, `SessionFilter`, `DeviceFilter`, then `CsrfFilter` and `SamlThrottleFilter`, `ProductAuthenticationFilter` on `/api/product/*` but the public keys of the IdP and `ScimAuthenticationFilter` on `/api/scim/*`.
2. **Tenant:** `TenantFilter` looks up the full `Host` in `platform.tenant_domains` through a cache. Only an `ACTIVE` tenant passes, and its id and entitlements (plan, grants, limit overrides) are bound to `TenantContext` for the rest of the request. In AWS that `Host` is the one of the viewer, which CloudFront passes on to the ALB (`modules/edge`).
3. **Session:** `SessionFilter` reads the session cookie and calls `AuthenticationService.resolveSession` in the tenant's schema. A found session puts a `Principal` into the security context. Without a cookie the database is not touched. It leaves out `/api/scim/*`, where `ScimAuthenticationFilter` asks `DirectoryTokenService` for the token, checks the plan and reads the body of up to 1 MiB, and `/api/product/*`, where `ProductAuthenticationFilter` hands the token to `ProductAuthentication` of `catalog` and makes the product the `Principal`.
4. **Device:** `DeviceFilter` binds the `__Host-device` token and its hash to `DeviceContext`, and lookups use only the hash. A missing cookie or a value the IdP never issued makes an unknown device. The trusted devices of the token are read in one query on the first question, by a login step or a limit, and kept for the request, so console and account requests never read them. A token of another tenant finds no row in this tenant's schema. `DeviceLookups` remembers tokens without a row for a minute and stops looking up an address that sent many, see [limits.md](security/limits.md).
5. **Controller and bus:** a controller in an audience dispatches one message. The bus runs Throttle, Security, Logger, Transaction and the handler, in that order. Security checks the role, then the feature a `@RequiresFeature` message needs, then the age of the login.
6. **Transaction:** `TenantTransaction` takes the schema name from the tenant UUID and runs `SET LOCAL ROLE` and `SET LOCAL search_path`. jOOQ queries carry no schema, so they hit that tenant's tables.
7. **Services:** the handler calls `*Service` methods of one or more contexts inside that one transaction.

SAML endpoints (`SsoEndpoint`, `ResumeEndpoint`, `MetadataEndpoint`) skip the bus and call `FederationService` and `AuthenticationService` directly. `SamlThrottleFilter` limits them.

## Background work in `worker`

1. **Publish:** a service writes an event to `platform.outbox` through `OutboxPublisher`, in the same transaction as the change. Events carry IDs only, except the alerts of `ops`, which carry display names and a tenant's host, never an address, `login.pressure`, which carries the exhausted budget, its steps and the time, and `catalog.product_outage`, which carries the name of the product, the number of tenants, the reason and the time. An event may wait until its `availableAt`, as the offboarding grace and the scheduled changes of `ops` do.
2. **Dispatch:** `OutboxDispatcher` picks up the event. `IdempotentHandler` runs the handler in a tenant transaction and records the event in that tenant's `processed_events`, so a repeat does nothing.
   A second `OutboxDispatcher` takes the events in `OutboundEvents.CALLING` alone, one a claim on each of `idp.outbound.threads` threads, and the first leaves them out. They call services of customers, which answer when they like, so a service that hangs holds one of those threads and no mail.
3. **Scheduled jobs:** every worker ticks `JobScheduler`, and a row in `scheduled_locks` lets only one of them run each due job. `TenantJobRunner` runs a job for each tenant in turn.

Handlers and jobs call services directly, without the bus.

## Tenant requests in `ops`

1. **Submit:** an operator of the API or the CLI sends `SubmitTenantRequest`, `RequestEntitlements` or `RequestAdminReinvite`, inside the working hours that `WorkingHours.ensureOpen` checks first. `TenancyService` checks the rules, seals the contact with the platform KEK and writes a `PENDING` row of `platform.tenant_requests`, without touching a tenant.
2. **Approve:** another operator of the API sends `ApproveRequest`, with the permission `tenants.approve` that the CLI lacks, inside the working hours, and `OperatorsService.ensureApprover` checks that it is an approver. `TenancyService.approveRequest` refuses the author and a second approval of one operator unless a lowered N is reached already, bumps the version of the request and adds a row of `platform.tenant_request_approvals`.
3. **Apply:** the approval that reaches N, `idp.ops.required-approvals`, applies the request in the same transaction: it creates the tenant in `APPROVED` and publishes `tenant.approved`, or saves the entitlements and publishes `tenant.entitlements_changed`. A re-invite is scheduled instead: `SCHEDULED`, with `tenant_request.due` waiting in the outbox until `idp.ops.change-delay` later, when `worker` counts its approvals again, checks that the tenant is still active and publishes `tenant.admin_reinvite_requested` under the request ID, or marks it `FAILED`. Until then any active operator vetoes it. From there `worker` provisions, serves or re-invites as for any event, and erases the contact of the request once it is used. A rejection, a cancellation or a veto erases it in `ops`, a failure in `worker`.

No tenant request skips the approvals. Locally `approve-local`, a one-off run of the `worker` image in the `local` profile, approves as a second operator. [ADR-012](adr/012-operator-requests-and-approvals.md) and [ADR-014](adr/014-hardened-operator-approvals.md) give the rules and the reasons.

## Operators in `ops`

1. **Accounts:** the context `operators` owns `platform.operators`, their passkeys, the open enrolments and the operator changes, and calls no other context. An operator is `INVITED`, `ACTIVE` with at least one passkey, or `REMOVED`, and is named everywhere by the ID of its row: the journal, tenant requests and approvals store it, and the API shows the display name and email beside it.
2. **Login:** `ops` serves the operator UI of `frontend/apps/ops` at `/` and the API under `/api`, on the host `ops.<domain>` alone (`OpsHostFilter`), which is also the relying party of every passkey. `POST /api/session/options` keeps a challenge in the HTTP session, and `POST /api/session` checks a discoverable passkey through `OperatorsService.login` and starts the session in `OpsSessions`. `OperatorPrincipalFilter` asks the operator's row on every request and hands the bus a `Principal` with the role `Operator`.
3. **Changes:** adding, re-enrolling and removing an operator, and granting and revoking the approver flag, are operator changes, which an operator submits in the UI and N approvers other than its author and its target approve, a grant every other active approver, inside the working hours, with the rules of tenant requests duplicated in `OperatorChange` so the two contexts stay unlinked. Only an approval made by an active approver after its sessions last ended and after it became an approver counts, so a re-enrolment, a removal, a removed passkey or a lost flag voids what came before, and `OperatorsService.countsApproval` gives that rule to `tenancy` for tenant requests. The approval that reaches N schedules the change: `SCHEDULED`, with `operator_change.due` waiting in the outbox until `idp.ops.change-delay` later. Until then any active operator but its target vetoes it.
4. **Apply:** `OperatorChangeDueHandler` in `worker` takes the due event while the change is still scheduled at its version, holds the change, the counted approvers, the target and the advisory lock of the break-glass in that order, checks the approvals, the target, the domain, the cap and the cooldown again with its own `OperatorChangesService`, and applies the change, recorded under the last approver with `applied_by: worker`, or marks it `FAILED` in a transaction of its own. `TenantRequestDueHandler` does the same for a re-invite.
5. **Enrolment:** a new or re-enrolled operator publishes the platform event `operator.enrolment_requested`. `worker` issues a one-time token and mails the link `https://ops.<domain>/enrol#token=…`, and enrolling a passkey from it makes the operator `ACTIVE`.
6. **Alerts:** an operator change that is scheduled, vetoed, applied or failed, and every break-glass run, publish `operator.alert` in the transaction of the fact, and a re-invite request `tenant_request.alert`, since `tenancy` does not know operators. `worker` turns both into one mail to every active operator and to `idp.ops.security-alert-email`, with a link to the change or the request in `ops`, naming operators and the tenant's host, never an address or a contact.

The CLI never submits an operator change. Its break-glass, `break-glass-add`, `break-glass-reenrol` and `break-glass-grant-approver`, adds an operator without approvals while fewer than N+1 operators are active or invited, re-enrols one while fewer than N+1 others are active, and makes one an approver while fewer than N+1 approvers are active or invited, at once and with an alert. Locally `local-operators`, a one-off run of the `worker` image, invites operators through the same break-glass, and their links land in Mailpit. [ADR-013](adr/013-operator-accounts.md) and [ADR-014](adr/014-hardened-operator-approvals.md) give the rules and the reasons.

## The product catalog in `ops`

`CatalogService` keeps the products of the platform. A change of one goes the way of an operator change, `PENDING`, `SCHEDULED`, then applied by `CatalogChangeDueHandler` in `worker`, through the same `DelayedChange` of the shared kernel. `catalog` does not know who is an operator: the handlers in `audience/operator` hold the session and check the approver, and pass `OperatorsService.countsApproval`, `worker` `holdsApproval`, to count the approvals. `SuspendProduct` and `RevokeProductKey` act at once.

Products reach tenants through `worker`:

1. An approved request writes `platform.tenant_products`, owned by `tenancy`, and publishes `tenant.entitlements_changed`. `TenancyService.activate` publishes `tenant.products_changed` for a new tenant that holds products.
2. A change or suspension of a product publishes `catalog.product_changed`, and `ProductChangedHandler` publishes `tenant.products_changed` for each tenant that holds it.
3. `TenantProductsHandler` takes both, and `service_provider.removed`, which may free an entity ID. It hands `FederationService.syncProducts` the products of the tenant from `tenancy` and `catalog`, and records in `tenant_products` whether each is `READY` or in `CONFLICT`.

The backend of a product calls the audience `product`, whose handlers find its Service Provider with `FederationService.runningProduct`, and ask `HeldProductsService` of `tenancy` only when there is none. [product-api.md](product-api.md) is for the teams of the products.

[ADR-017](adr/017-product-catalog.md) gives the rules and the reasons.

## Logins of a user

A user of `identity` has an email, a username or both. `IdentityService.findByLogin` finds them by either for the login, the password reset and a new device, and `LoginsView.shown` is what the journal, the refusal page and the passkey of a new device call them by. The lists, the card and the sessions carry both apart, and the pages pick with `loginOf` of `@idp/api-client`. For a user with an email the tokens of an invitation and a reset are issued by the mail handlers in `worker`. For one without, `AccessLinkService` issues them in `app`, and the admin hands the link over: `AccessLink.vue` of the console draws it as a QR code, `LinksView.vue` prints those of many, and the login app opens it on the pages of the mailed links. What changes in how such a user signs in goes to `user_notices` in the transaction of the change. `CompleteFlow` answers what `UserNoticeService` finds due, `NoticesStep.vue` of the login shows it, and `ConfirmNotices` of `account` deletes what the user knows of. [ADR-026](adr/026-users-without-an-email.md) gives the rules and the reasons.

## Groups of users

`GroupService` of `identity` owns the groups and their members, and knows nothing of services. `federation` owns `sp_group_assignments` and lets a user into a Service Provider who is assigned to it directly or belongs to a group that is, asking `GroupService.groupsOf` in the same transaction. The check runs at every login, so a change counts from the next one. A Service Provider lists its direct users and its groups, and `FederationService.accessOf` tells for one user how they get into each.

## The directory of a customer

The audience `scim` turns what Entra ID and Okta send into a `DirectoryChange` for `DirectoryService` or a list of `MemberEdit` for `GroupService`, both of `identity`. `ScimInput` holds the quirks of the vendors, so nothing behind it knows them. `User` tells the block of the directory from one by an admin. The handlers end the sessions of a user the directory stopped in the same transaction. `DirectoryTokenJob` in `worker` finds the tokens that end soon and publishes an event for each, which `DirectoryTokenMailHandler` mails to the admins. [ADR-018](adr/018-groups-and-directories.md) gives the rules and the reasons, and [directory.md](directory.md) is for the admins of customers.

## Import of users

`UserImportService` of `identity` brings users in from a CSV file. `app` only stores the sealed file in `user_imports` and publishes an event. `worker` takes each step by an event, under the entitlements the tenant has at that moment (`UserImportHandler`):

1. **Check:** `CHECKING` becomes `READY` with a report of what the file would do, or `REFUSED`. Nobody is touched.
2. **Start:** an admin confirms, which makes it `APPLYING`.
3. **Batches:** the check and each batch find the user of a row by its email or its username and judge it by the same rules (`Matches`), since a user may change in between. 100 rows in one transaction with the position and the event of the next batch, due 10 seconds later. An event at an older version does nothing, so a repeat or a batch cut off by an admin changes nobody.
4. **End:** `DONE`, or `CANCELLED` by an admin, by a plan that no longer includes it, or a day without a step. The file goes with it.

## Accounts in the services of a tenant

`outbound` keeps the accounts of users in the services of a tenant over SCIM 2.0. `OutboundService` holds the connections and calls nobody. `OutboundSync` calls, and only `worker` has it:

1. **Change:** `identity` publishes `user.changed`, `user.email_changed`, `user.erased` and `group.members_changed`, `federation` `service_provider.access_changed`. None says what changed.
2. **Request:** `OutboundRequestHandler` marks each connection that is on and publishes one `outbound.sync_due`, unless one is on its way.
3. **Turn:** `OutboundSync.turn` compares everybody with access against the rows of `scim_accounts` and takes up to 50 accounts or a minute, those who leave first. It decides again for each user right before the call, and each call stands between two transactions. Then it publishes the next turn, or ends.
4. **Failure:** a fault of the service stops the turn, and the next one waits from a minute up to an hour. A fault of one account is noted and holds up nobody, and so is a user without an email, for whom the service is not called. Neither fails the event.
5. **Night:** `OutboundJob` requests a sync of every connection and tries again what was refused.
6. **Mail:** a service that failed for a day publishes `outbound.broken` once, and `ProvisioningMailHandler` tells the admins.
7. **Outage of a product:** every 15 minutes `ProductOutageJob` gathers what our own products fail with across the tenants. `ProductOutages` of `catalog` publishes `catalog.product_outage` for one that failed for an hour or answered single accounts with a `5xx` for as long while no other call worked, and `ProductOutageMailHandler` tells the operators.

A product of ours has no token and no address of an admin. `OutboundSync` asks `ProductServices` for both at every turn, outside a transaction, and `SignedProductServices` of `worker` composes them: whether the tenant holds the product from `tenancy`, the SCIM URL from `ProductAccounts` of `catalog`, and a JWT signed with `SigningKeys`. When the URL is another one than that of the last turn, the accounts known so far go. `tenant.products_changed` requests a sync, so a product that moved or runs again needs nobody. `app` publishes the public keys at `/api/product/keys`. [product-scim.md](product-scim.md) is for the teams of the products.

`app` stores the connections through `AdminProvisioningController` and tries none itself: `outbound.check_due` has `worker` do it.

In AWS every call leaves through the egress proxy of `infra/egress-proxy`, which checks the address in place of `worker`, see [communications.md](security/communications.md#addresses-a-user-gives).

The number of the turn is the version of its event, so a repeated or late one does nothing. [ADR-019](adr/019-outbound-scim.md) gives the rules and the reasons, and [provisioning.md](provisioning.md) is for the admins of customers.

## Frontend

- **Apps:** `login` shows the sign-in and the pages of mail links in `AuthCard`, on the `CardPage` of `@idp/ui` that the signed-out page of the console shares. `console` shows the account and admin pages in `AppShell`, with a sidebar from 1024px and a drawer below. Each imports `@idp/ui/styles` and its own `layout.css`, the classes its pages lay out with, once in `main.ts`, and a layout lives in the app that uses it. `ops` is the operator UI, English only, which imports `@idp/ui/styles` with its own `theme.css`, values of its own for the tokens and a denser layout, and shows an `EnvironmentBanner` on every page. Gradle packs its build into `ops.jar`, and it never goes to S3.
- **`@idp/ui`:** the design tokens as CSS custom properties in `src/styles/tokens.css`, the reset, focus ring and touch targets in `base.css`, the primitives `Button`, `Field`, `Banner`, `Badge`, `Section`, `PageHeader`, `Meter`, `DescriptionList`, `Logo`, `LanguageSwitcher` and `CardPage`, the overlays `Dialog`, `ConfirmDialog`, `Drawer`, `Menu` and `UserMenu`, which share `overlay.css` and `menu.css`, `DataList`, a table from 640px and cards below, and `TotpSetup`, the QR code and key of a new authenticator app. Components style themselves in scoped CSS with the tokens, which Vite extracts into static files, and carry no `style` attribute. The login build carries nothing that only the console uses.
- **Reka UI:** only Dialog, AlertDialog and DropdownMenu, which style through the CSSOM. Select, Combobox, ScrollArea, Splitter and every part with a Viewport create `<style>` elements, which the CSP blocks, so ESLint refuses their import. A choice of a value is a native `<select>`, except the language in `UserMenu`, a radio group of DropdownMenu.
- **i18n:** `createI18n` finds the language in the cookie `__Host-locale`, then in the languages of the browser, else English, and `useI18n(dictionaries)` gives `t`, `n` and `d`. `@idp/ui`, `login` and `console` each have dictionaries `en`, `ru` and `ja` in `src/i18n`, typed from the English one, so a missing key or a wrong placeholder fails `vue-tsc`. Rich text is not supported: a text with a link is split into separate keys, never put through `v-html`. Only a pick in `LanguageSwitcher` or `UserMenu` creates the cookie, and `createI18n` renews it.
- **Hub:** `console/src/admin/hub` shows what the plan lacks. `HubBadge` marks a paid feature, `HubAction` stands in for a paid action and opens `HubExplanation` without calling the API, and `ReadOnlySettings` shows saved settings the plan may not change. The explanation names the sales contact of `GET /api/admin/entitlements`, and a mutation refused with `feature_required` or `user_limit_reached` opens it too. The Plan page, `admin/plan/PlanView.vue`, reached from the navigation and the plan badge of the top bar, lists the features the console shows (`SHOWN_FEATURES`): those it has pages for, and the own address, which an operator sets, the users against their limit in a `Meter` and the sales contact.

[ADR-011](adr/011-design-system-and-i18n.md) gives the reasons, and [ADR-020](adr/020-vue-for-the-pages.md) says why the pages are Vue apps and not rendered on the server.

## Actors

A `Principal` pairs an `Actor` with a role. Service methods that write audit records take the `Actor` explicitly: `User`, `Product` for the backend of a product, `Directory` for the directory of a customer, `Operator`, `System` for `worker`, `migrator` and the login pressure alert of `app`, or `Anonymous` for a failed login. In `ops` the API takes the operator from a passkey login, named by the ID of its row in `platform.operators`, and the operator CLI builds the principal from its caller's identity.

## Where things go

- **New table:** a new `V<n>__*.sql` in `backend/db/src/main/resources/db/platform` or `db/tenant`, an entry in `tableOwners`, access only from the owner's `adapters/persistence`.
- **New endpoint:** the contract in `contracts/openapi` first, then the message, its `*SecurityConfig` entry, the controller and its request and response types in the audience, and its row in `docs/security/authorization.md`. A command of `admin` or `account` either needs a fresh login, through `RequiresFreshAuthentication`, or is listed with its reason in `withoutFreshAuthentication` of `ArchitectureRules`. A message of `admin` either carries `@RequiresFeature`, or is listed with its reason in `freeAdminMessages`. A context type never goes over HTTP.
- **Sensitive action:** a record through `AuditLog`.
- **Security control:** its row in `docs/security/asvs-l2.md`.
- **Work without a user:** a handler or job in `worker` that calls services.
- **Text of the frontend:** a key in the `en`, `ru` and `ja` dictionaries of the package or app that shows it. The operator UI, `frontend/apps/ops`, is English only and keeps its texts in its templates.
- **Paid action in the console:** a `HubAction` in its place while the plan lacks the feature. A new `Feature` fails `vue-tsc` in `SHOWN` of `admin/entitlements.ts` until it is decided how the console shows it.

## Other documents

- `docs/adr/`: 001 baseline, 002 audiences and bus, 003 password hashing, 004 SAML library and keys, 005 database roles and connections, 006 state and consistency, 007 release compatibility, 008 versions over HTTP, 009 AWS infrastructure, 010 tenant plans and entitlements, 011 design system and i18n, 012 operator requests and approvals, 013 operator accounts, 014 hardened operator approvals, 015 trusted devices and login budgets, 016 TLS behind the load balancers, 017 product catalog, 018 groups and directories, 019 outbound SCIM, 020 Vue, 021 own IdP core, 022 Java and its image, 023 list of users, 024 another device, 025 overview of an admin, 026 users without an email
- `docs/security/`: ASVS map, authorization, authentication, sessions, limits, input validation, data protection, crypto inventory, logging, communications, dependencies and runbooks
- `docs/testing.md`: test layers, tools and fixtures
- `docs/release.md`: releases and rollbacks of an environment
- `docs/portability.md`: what replaces each AWS service on premises, and the order of a move
