# Limits

Every limit a client can reach. Limits in Postgres survive anything. Limits in Valkey stop being enforced when Valkey fails, and the failure raises an alert, so the Postgres limits are the ones that protect an account.

## Limits at the edge

The WAF of CloudFront counts every request by the address of the viewer, across tenants, over a sliding window of five minutes, and answers `429` beyond a limit until the rate drops below it again.

| Requests | Per address in 5 minutes |
|---|---|
| All, the files of S3 included | 20,000 |
| `/api/*` and `/saml/*` | 10,000 |

They stop floods before `app` and leave the fine limits to the tables below, so a company behind one NAT address must not reach them. The limits of `app` let one address start 30 flows a minute, 150 logins in the window at about 15 requests each, and a signed-in user of the console makes a few requests a minute: 10,000 leaves room for that load and hundreds of users working at once behind the same address. A single client reaching 33 requests a second to `app` is not a person. The limits live in `modules/edge` and `edge.tftest.hcl` holds them to this table.

`app` counts by the same address: CloudFront sends it as `CloudFront-Viewer-Address`, the one header `app` trusts, and the ALB takes only requests of the distribution, so nobody can skip the WAF or name another address. The `prod` profile refuses to start with an empty `CLIENT_IP_HEADER`, under which every client would share the address of the ALB, and with `X-Forwarded-For` or `Forwarded`, which keep what the client sent.

## Limits by caller

Valkey counts these in `app`, one bucket per message, and every key holds the tenant, so tenants share nothing. An address is stored as a keyed HMAC, and so is the token hash of a device. A message checks the address first, so a blocked address spends nothing of its tenant.

| Messages | Per address, per device for a known one | Per tenant, known devices | Per tenant, unknown devices |
|---|---|---|---|
| Starting a flow, entering a login, asking for a challenge or an enrollment | 30 a minute | 6,000 a minute | ⌈6,000 × f⌉ a minute, at least 120 |
| Password, TOTP, recovery code, passkey, confirming an enrollment, using the token of a link | 10 a minute | 1,000 a minute | ⌈1,000 × f⌉ a minute, at least 20 |
| Asking for a password reset or an email change | 5 an hour | 500 an hour | ⌈500 × f⌉ an hour, at least 10 |
| In the account: the current password, confirming a TOTP or a passkey | 10 a minute, per user | None, only a session gets here |
| In the admin area: inviting a user | 100 an hour, per admin | None, only an admin session gets here |
| In the admin area: resending an invitation | 10 an hour, per admin | None, only an admin session gets here |
| In the admin area: issuing links that let users without an email in, at most 100 users a call | 60 an hour, per admin | None, only an admin session gets here |
| In the admin area: issuing a link for a new password | 30 an hour, per admin | None, only an admin session gets here |
| In the admin area: uploading a file of users | 20 an hour, per admin | None, only an admin session gets here |
| In the admin area: starting an import of users | 5 an hour, per admin | None, only an admin session gets here |
| In the admin area: setting the address of a service, or trying it again | 30 an hour each, per admin | None, only an admin session gets here |
| In the admin area: sending every account of a service again | 10 an hour, per admin | None, only an admin session gets here |
| In the admin area: a list of users, of the members of a group or of the users of a service, a page of the audit log or the overview | 600 an hour each, per admin | None, only an admin session gets here |
| Any other message | 300 a minute, per user with a session, per address without | None |
| SAML SSO, `/saml/sso` | 30 a minute | 6,000 a minute | The same bucket |
| SAML SSO, `/saml/sso/{id}` and `/saml/resume/{id}` | 30 a minute, per device for a known one, in the bucket of `/saml/sso` | 6,000 a minute | The same bucket |
| SAML metadata | 120 a minute | None, so nobody can keep the SPs of a tenant from it | None |
| A product giving or taking access, `/api/product/users` | 600 a minute for each of the two, per product | None, only a product gets here |
| The directory of a customer, `/api/scim/*` | 3,000 a minute for each kind of call, per token | None, only a directory gets here |
| Refused tokens on `/api/product/*`, and apart from them on `/api/scim/*` | 30 a minute | None |

The other rows above have no budgets: one bucket per tenant, or none, serves every device.

A device is known when its `__Host-device` cookie has a live row in the tenant (`docs/security/sessions.md`), which only a login with MFA or a passkey gives. Known devices keep the numbers these limits had before there were budgets, and an attacker cannot spend their bucket. Unknown devices share a smaller one, f = clamp(users / 10,000, 0.02, 1), where users are the invited and active users of the tenant. A tenant of 30 people then takes 20 guesses a minute from browsers none of them used before, while its people log in from their own, and a tenant of 10,000 users or more gives unknown devices as much as known ones. A tenant that lets users of the role `USER` log in with a password alone gives unknown devices the whole number of known ones: such a login trusts no browser, so its users never become known, and the small budget would let two addresses lock all of them out. Spraying such a tenant then meets the limits it had before budgets. `app` keeps each tenant's count and policy for 10 minutes, so a flood of new devices costs no query per request, and a change of the policy reaches the budget within that time. A refusal by the budget of unknown devices answers `429` with `Retry-After` and `{"error":"new_device_limited"}`, so the login page can tell the person to use a device they logged in from before. Every other refusal has no body.

For a known device the per-address limit counts per device, so an office behind one address is limited only by its devices. An unknown device behind the same address still counts by the address.

The device is looked up before the first rule can refuse, so a made-up cookie would turn each refused request into a query. `app` remembers a token with no live row for a minute, and an address that presented 30 such tokens in a minute gets no lookup until the minute ends: its browsers count as unknown and by that address meanwhile. Each instance counts on its own.

SAML does not pass the bus, so `SamlThrottleFilter` counts its requests on the same port, after the tenant, the session and the device are known. The entry `/saml/sso` stays per address, and its tenant rule has no budget: an SP sends the browser there cross-site, and such a request carries no `Strict` cookie, so no device is known. The two requests after it are navigations of the same site and carry the cookie.

`BearerRefusals` counts the refused tokens on the same port. Nobody guesses a signature, so the limit keeps a flood out of the log of security events, and a product behind the same address goes on. Every user a product creates gets one mail, so a stolen key of a product can send 600 invitations a minute in each tenant that holds it, up to the user limit of a FREE one, until an operator revokes it. A product that brings the users of several tenants at once can reach the limit of the edge for its address, see [Pace](../product-api.md#pace).

`THROTTLE_ENABLED=false` removes these for load tests, and `THROTTLE_MULTIPLIER` multiplies every capacity in this table and keeps its period. The local environment sets the multiplier to 100, because every local request comes from one address. `app` refuses to start in the `prod` profile with either setting changed, and a multiplier below 1 is refused everywhere. Staging runs the `staging` profile, which checks everything that `prod` does and lets a load test set `THROTTLE_ENABLED=false`, never the multiplier. `ops` and the operator CLI have no such limits: VPN and IAM stand in front of them. That covers the writes of `ops` without a session too, the options and the answer of a login and of an enrolment: the internal ALB admits only the VPN, a passkey has no secret to guess and every assertion answers a challenge spent before its check, an enrolment needs a token of 256 bits, and a refused login or enrolment is a record of the operator journal. Each request for options keeps one challenge in an HTTP session in memory, which replaces the one before and ends after 30 idle minutes, so a client on the VPN that asks again and again holds at most one small session for each cookie it drops. The rule `throttleOnlyInApp` of `ArchitectureRules` keeps Throttle out of `ops`, `worker`, `migrator` and the audience `operator`.

A mail is limited by the caller and not by the mailbox, because a limit per login would tell that the login exists. So many addresses can still send one person many reset mails, up to the tenant bucket, and each new mail cancels the link of the previous one. Nobody gets into the account this way.

## Limits by account

Postgres counts these, so they hold without Valkey and with `THROTTLE_ENABLED=false`.

| Subject | Limit |
|---|---|
| Password attempts | Three free failures, then a delay from 1 second doubling up to 15 minutes. On a device trusted for the user, counted on that device's row of `trusted_devices` instead of the credential (ADR-015) |
| TOTP attempts | The same delay, counted apart from passwords. On a device trusted for the user, counted on that device's row of `trusted_devices` instead of the credential (ADR-015) |
| Live sessions | 10 per user, the one seen longest ago is revoked |
| Checks of a credential | One at a time on a flow, a parallel request gets `409` without spending an attempt |

## Limits by tenant

| Subject | Limit | Beyond it |
|---|---|---|
| Open flows | 100,000 | `429` |
| Accepted SAML requests waiting for the browser | 100,000 | `429` |
| Users, invited and active | `MAX_USERS` of the plan: 100 on `FREE`, none on `HUB`. An approved entitlement request can override it either way | `409 user_limit_reached` |
| Groups | 1,000 | `422` |
| Tokens for the directory | 5, each for at most 365 days | `422` |
| Imports of users that did not end | 1, given up a day after its last step | `409` |
| Users an import brings in | 100 every 10 seconds, so the invitations stay within the rate of the mail service | The rest waits for the next batch |
| Notices for a user without an email | 5 of each of the 5 kinds, for 90 days | The oldest of the kind goes, and the journal keeps every change |
| Calls of the services of a tenant | One turn of a connection at a time, of at most 50 accounts and a minute, on 4 threads for all tenants in each `worker`. A call has 15 seconds, 5 of them to connect, and 256 KiB for its answer | The next turn. A service that fails waits from 1 minute up to an hour |

A flow lives for 15 minutes and is one of the few rows an anonymous caller can add. The others are the challenge of a passkey, which needs a flow and expires in 5 minutes, and the event and the audit row of a reset request, which only the limits by caller bound. The tenant limit on starting flows lets in 90,000 in that time, so with Valkey up this limit cannot be reached, and nobody can shut logins out by filling it. It exists for the time Valkey is down, when it bounds the rows. Then a botnet can fill it, and every login of that tenant waits until flows expire. Other tenants do not notice, since each counts its own schema.

The user limit counts invited and active users. Blocked users do not count, so blocking one makes room, and unblocking one needs room as much as creating one does. Every way of creating a user that the limit covers goes through `IdentityService.invite` or `ensureUser`, which takes a transaction-scoped advisory lock keyed by the tenant, counts, and creates in the same transaction, so two parallel creations at the last free place let one through. Unblocking takes the same lock. An import of users counts under the same lock, and leaves out the rows that find no place. The check runs only where the entitlements of the tenant are bound: by `app` for a request, and by `worker` for an import. Other work of `worker`, `ops` and the migrator do not check it. The system paths are exempt by name as well, so the first admin of provisioning and the re-invited admin of a recovery are created in a full tenant.

After a downgrade or a lowered override a tenant may hold more users than its limit. Nobody is blocked or removed, but no user is created or unblocked until the count drops below the limit. A plan change reaches `app` within the TTL of the tenant cache.

## Limits on a request

| Subject | Limit | Beyond it |
|---|---|---|
| Body of an API or SAML request | 32 KiB, the same on every tenant | `413` |
| Time of the database for a request | A statement runs 5 s and a transaction idles 10 s in `app`, 10 s and 30 s in `ops`. A connection of the pool is waited for 5 s, see [Timeouts to the database](../../infra/terraform/README.md#timeouts-to-the-database) | `500` |
| Upload of SP metadata, `POST /api/admin/service-providers` | 160 KiB for the form, kept in memory. The importer refuses a file over 128 KiB | `413`, then `422` |
| Upload of a file of users, `POST /api/admin/user-imports` | 2 MiB and 16 KiB for the form, kept in memory, and 2 MiB for the file with at most 10,000 rows | `413`, `422`, then a refused import |
| Users or groups in one assignment or revocation, users added to or taken out of a group | 500 | `400` |
| Users in one call that issues links, `POST /api/admin/users/activation-links` | 100 | `400` |
| Members in one page of `GET /api/admin/groups/{id}/members` | 100 | The next page after the last one shown |
| Records in one page of the journal, `GET /api/admin/audit` | 100, 50 when not asked | `400` |
| Operator changes in one answer of `GET /api/operator-changes`, changes in one of `GET /api/catalog-changes` | 100, newest first, besides every pending or scheduled operator change, which stay listed while they can be decided or vetoed | Older ones are not listed |
| Decided requests in one answer of `GET /api/requests` of `ops` and in `cli requests` | 100, newest first. Every pending or scheduled one is on the first page besides | The API goes on from `next`, the CLI does not list older ones |
| Tenants in one answer of `GET /api/tenants` of `ops`, length of its search | 50 by default, at most 100, newest first. 200 characters | `400` for a larger page, `422` for a longer search |
| Reason of a rejected or vetoed request or of a rejected or vetoed operator change | 500 characters | `422` |
| Body without a length | Refused, a browser always sends one. A directory with a token may send chunks | `411` |
| Body of a SCIM request | 1 MiB, read only after the token was checked | `413` |
| Users who join a group in one SCIM request | 5,000 | `400` |
| Page of a SCIM list | 100, also when more are asked | A shorter page |
| Client version | At least `MIN_CLIENT_VERSION`, when set | `426` |
| AuthnRequest, decoded and inflated | 32 KiB, counted while inflating | Error page |
| RelayState | 1 KiB | Error page |
| Depth of an XML element, attributes of one element | 100 levels and 200 attributes, the limits of the JDK parser (`jdk.xml.maxElementDepth`, `jdk.xml.elementAttributeLimit`), in AuthnRequests and metadata. Tests hold them, so a change of the JDK or of its JAXP settings fails (`AuthnRequestValidatorTest`, `MetadataImporterTest`) | Error page or `422` |
| Body of a request to `ops` | 64 KiB, a passkey response is a few KiB and the API takes small JSON. Refused before Tomcat reads it, by the same `RequestSizeFilter` as the API | `413`, `411` without a length |
| Age of an AuthnRequest | 3 minutes after IssueInstant, with 3 minutes of skew either way | SAML error at the ACS |

The largest legitimate body is a passkey attestation of a few KiB, and an AuthnRequest is about as large. SAML bindings ask for a RelayState of 80 bytes at most, which SPs that carry a return URL exceed.

An accepted AuthnRequest waits 15 minutes for its browser, like a flow, and is one more row an anonymous caller can add: an unsigned request needs only the EntityID of an SP. Its ID stays for as long as its IssueInstant would be accepted, so a replay is refused within that time and an old copy is refused for its age.

## Expensive operations

| Operation | Cost | Protection |
|---|---|---|
| Argon2id hash | About 40 ms of a CPU and 19 MiB | `HashLimit` runs one hash per vCPU with a queue of two and a wait of one second, then answers `429`. The permit comes before the attempt is counted, so overload does not count as a guess. No connection is held meanwhile |
| Flow start | One row and a key derivation | The limits above |
| Passkey signature | Milliseconds | A challenge is spent before the signature is checked |
| KMS call | A network round trip | Keys stay in a cache for 5 minutes, and a failure answers `500` without proceeding |

## Logging

A refusal by a limit reaches the log of security events as `event=throttle.rejected` with the message, the dimension, the budget (`known`, `unknown` or `none`, which every refusal of `SamlThrottleFilter` carries) and the tenant, and never the address. It does not reach the audit journal: a row per refusal would turn the flood it stops into writes on Postgres. A refusal by a login budget also counts `idp.login.budget_exhausted`, and the first of a tenant in an hour, gated in `app`'s memory and by a Valkey `SET NX` of one hour, records `login.pressure` in the tenant journal, publishes it for `worker` and writes `event=login.pressure`, see [logging.md](logging.md). With Valkey down no gate is claimed and nothing is recorded. A report that fails keeps the gate for the hour, so that hour of the tenant has no journal entry and no mail to its admins, only an `ERROR` line, `event=login.pressure` and the metric. A refused AuthnRequest goes the same way as `event=saml.request_rejected` with the reason and the tenant, and nothing of the request.
