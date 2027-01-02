# Input validation

The rules for every input the IdP takes from outside, alone and in combination, and the answer to an input that breaks them. A new input adds its row here in the same pull request. Its contract in `contracts/openapi` carries what JSON Schema can say: types, formats, enums, numeric ranges and list sizes.

## Where it is checked

- **On the server.** The login pages and the console check a field only to help the person typing, and the server checks it again. A rule that lives only in the frontend is not a rule.
- **Size first**, see [limits.md](limits.md): a body over 32 KiB, an upload over 160 KiB and a list of more than 500 users are refused before anything reads them.
- **Binding**, in the audience: a body is JSON bound to a fixed type and decoded once. An unknown field, a missing required one, a value of the wrong type, and a malformed UUID, time or enum value answer `400` with no body, in a body, a path or a query alike. A number that does not fit its type is malformed too, so no input wraps around. A query parameter the contract does not list is ignored.
- **Domain:** a value type checks itself when it is built, and a broken rule is a `DomainRuleViolation` that answers `422` with no body, because its message may quote the input.
- **Contracts:** `auth.yaml` for the login, `account.yaml`, `admin.yaml`, `product.yaml`, `scim.yaml` and `ops.yaml`. The contract tests check that the controllers and the contract name the same operations, request fields and query parameters, and that every response carries exactly the fields of its schema (`FlowContractTest`, `AccountContractTest`, `AdminContractTest`, `OpsContractTest`).

## Values

| Input | Where | Rule | Otherwise |
|---|---|---|---|
| Email | Invitation, `PUT /api/product/users`, `userName` of SCIM, change of the own email, contact of a tenant request or a re-invite request | At most 254 characters, one `@` with no whitespace. Trimmed for a user (`Email`), not for the contact of a request (`SealedContact`) | `422` |
| Username | Invitation, `PUT /api/admin/users/{id}/username`, `userName` of SCIM without an `@`, `PUT /api/product/users` | 1 to 64 letters of ASCII, digits, `.`, `_` and `-`, the first a letter or a digit, after NFKC and trimming, so full-width characters count as the plain ones (`Username`). Unique in the tenant whatever its case. `null` takes it away | `422`, `409` for a managed user, `400` when the body leaves it out. Over SCIM `400` with `invalidValue` |
| Login, searched login | Login flow, password reset, code for a new device, user search | Any string, looked up by its blind index, as an email with `@` and as a username without, so it matches a whole login or nobody | An unknown login walks the same steps as a real one, see [authentication.md](authentication.md). A search finds nobody |
| Password | Invitation, reset, change | 8 to 128 code points, not on the banned list, no word of the user's context or the product (`PasswordPolicy`) | `422`. A login with a longer one is a wrong password and is never hashed |
| TOTP code, recovery code, token of a link | Login, account, recovery | Any string, compared with what is stored | A wrong credential, `422`, or `410` for an expired token |
| Device cookie | `__Host-device` on `/api/*` and `/saml/*` | 43 base64url characters (`DeviceToken.parse`) | An unknown device, the request goes on |
| Page to lead back to after a login | `return` of `/login/`, read by the page alone | A path under `/console/` of the same host once the browser has resolved it (`returnAddressOf`, `pages.test.ts`) | The first page of the console |
| Username of a link | `login` in the fragment of `/invite` and `/reset-password`, read by the page alone | 1 to 64 letters of ASCII, digits, `.`, `_` and `-`, the first a letter or a digit (`takeLink`, `pages.test.ts`). Shown for the password manager and never sent | The page shows no username |
| Reason of a refusal | `reason` of `/login/no-access`, read by the page alone | `email` (`refusalOf`, `pages.test.ts`) | The text for a user without access |
| Count of passkey offers | `__Host-passkey-offers` on `/api/flows/{id}/complete` | `1` or `2`, a dot and at most 10 digits (`PasskeyOfferCookie`) | No offer so far, the login goes on |
| Passkey | Login, enrollment | base64url decoded once, then checked by the WebAuthn verifier against the challenge | `400` for a value that is no base64url, a refused credential otherwise |
| Role, SP settings, target type of the journal, role and status that narrow the list of users | Admin API | One of the values the contract lists, in upper case | `400` |
| Time and ID of a cursor | `GET /api/admin/audit`, `GET /api/admin/users`, `GET /api/tenants` and `GET /api/requests` of `ops` | An ISO 8601 instant and a UUID | `400` |
| Reference of a refused or failed login | `GET /api/admin/audit` | Two groups of 4 capital letters or digits with a hyphen between them | `400` |
| Session timeouts of the policy | `PUT /api/admin/policy` | Idle 300 to 3,600 seconds, absolute from the idle one up to 86,400 (`TenantPolicy`) | `422` |
| Page of the journal or of the users | `GET /api/admin/audit`, `GET /api/admin/users` | `limit` 1 to 100, 50 when left out | `400` |
| `If-Match` | Policy, its reset (`POST /api/admin/policy/reset`), SP settings, a group | A quoted version of at most 18 digits | `428` without it, `412` for another version or another form |
| Users of an assignment or a group | `POST .../users`, `.../members` and their `/removal` | 1 to 500 UUIDs, none null | `400` |
| Users who get a link | `POST /api/admin/users/activation-links` | 1 to 100 different UUIDs, none null, each an invited user without an email | `400`, `404` for an unknown user, `422` for one who may not have a link. One bad user refuses all |
| Name of an SP | Upload | 1 to 200 characters after trimming | `422` |
| Name and description of a group | `POST`, `PUT /api/admin/groups` | A name of 1 to 200 characters after trimming, unique in the tenant whatever its case. A description of at most 500. No control characters (`Group`) | `422`, `409` for a taken name |
| Notices a user confirms | `POST /api/account/notices/confirmation` | 1 to 25 different UUIDs, none null. Those of nobody or of another user do nothing | `400` |
| Groups of an assignment | `POST .../groups`, `.../groups/removal` | 1 to 500 UUIDs, none null | `400` |
| Name of a user | Invitation, `PUT /api/product/users`, SCIM | 1 to 200 characters after trimming, no control characters (`IdentityService.checkedName`) | `422` |
| Token of a product | `Authorization` on `/api/product/*` | At most 4,096 characters, a JWT with `ES256`, a `kid` of its issuer, the origin of the tenant as the only audience, `iat` and `exp` at most 5 minutes apart (`ProductTokens`) | `401` without a reason |
| Token of a directory | `Authorization` on `/api/scim/*` | Any string, its SHA-256 compared with the stored ones | `401` without a reason |
| SCIM body | `/api/scim/v2` | JSON of any shape: attributes the IdP keeps are read by name in any case, and the others are ignored, so binding refuses no unknown field here (`ScimInput`) | `400` with `scimType` |
| SCIM filter | `filter` | One `eq` on `userName`, `emails.value`, `externalId` or `displayName`, the value in quotes or without (`ScimFilter`) | `400` with `invalidFilter` |
| External ID | SCIM | 1 to 256 characters, no control characters | `400` with `invalidValue` |
| Name and life of a directory token | `POST /api/admin/directory/tokens` | 1 to 100 characters, 1 to 365 days | `422` |
| Address of a service | `PUT /api/admin/service-providers/{id}/provisioning` | At most 2,048 characters: `https` on port 443 to a name with a dot whose last label starts with a letter, so no IP address in any spelling, without user info, query, fragment and `..` (`ServiceUrl`). `worker` checks the addresses behind the name before each call (`GuardedHttp`) | `422`, then the problem `NOT_ALLOWED` |
| SCIM URL of a product | `POST /api/catalog-changes` of `ops` | The same (`ServiceUrl`). Named in every change of the settings, null for none | `422`, `400` when it is left out |
| Token of a service | The same request, always with the address | 1 to 4,096 printable ASCII characters, no spaces | `422` |
| Answer of a service | SCIM calls of `worker` | At most 256 KiB in 15 seconds, no redirect followed. Read are the status, `Retry-After`, `patch.supported`, `totalResults`, and `id` and `userName` of an account. An ID has at most 512 characters and stays one percent-encoded segment of a path (`ScimClient`) | A problem of the connection or the account, never the answer itself |
| File of a user import | `POST /api/admin/user-imports` | A form of at most 2 MiB and 16 KiB, a file of 1 byte to 2 MiB. The name and the type of the part are never read | `413`, `415`, `422`, `400` without a file |
| Content of a user import | The same file, read by `worker` | CSV in strict UTF-8, separated by commas or semicolons, 1 to 10,000 rows. The header names `email`, `username` or both, and maybe `name` and `groups`, and nothing else (`CsvFile`, `ImportFile`) | The import becomes `REFUSED` with a reason |
| Row of a user import | The same file | An email, a username or both, by the rules of an address, a username, a name and a group name above, and at most 50 groups. No login and no user twice. The two logins are those of one user, and an email for a user who has none is refused, or a file could hand the account to a mailbox (`ImportFile`, `UserImportService`) | The row changes nothing and is reported |
| Subject of a user | `DELETE /api/product/users/{subject}` | Any string, compared with the subjects of the calling product | `404` |
| Subdomain | Tenant request | 3 to 30 characters of `a-z`, `0-9` and `-`, a letter first, a letter or a digit last, no `--`, no `t-` prefix, not reserved, and only with `CUSTOM_SUBDOMAIN` in the target entitlements, which then requires it (`Subdomain.chosen`) | `422` |
| Search, status and plan of the tenants | `GET /api/tenants` of `ops` | Trimmed, at most 200 characters and no control character (`TenancyService`). A name of a status or a plan. `%` and `_` stand for themselves | `422`, or `400` for an unknown name |
| Company name, customer reference, reason of a rejection or a veto | Tenant request, `POST /api/requests/{id}/reject`, `POST /api/requests/{id}/veto` | Trimmed, at most 200, 100 and 500 characters. A company name and a reason not blank (`TenantRequest`) | `422` |
| Plan, feature, limit | Tenant and entitlement requests of the operator API and the CLI | One of the values the contract lists, in upper case | `400`, a usage error of the CLI |
| Limit override | Tenant and entitlement requests, `--limit <LIMIT>=<value>` of the CLI | A whole number of at least 0 (`TenantRequest`, and a CHECK of the table) | `400` for no number, `422` for a negative one, a usage error of the CLI |
| Products of a tenant | Tenant and entitlement requests of the operator API | IDs of products in the catalog. Leaving the field out keeps those the tenant holds | `400` for no UUID, `404` for an unknown product, `422` for a new one that is suspended |
| Sales contact | `idp.sales-contact` (`SALES_CONTACT`) of `app` | Blank for none, else an `https:` link with a host or a `mailto:` link with an address, schemes in lower case, not trimmed (`salesContactOf`) | `app` does not start |
| Corporate domains of operators | `idp.ops.operator-email-domains` (`OPS_OPERATOR_EMAIL_DOMAINS`) of `ops` and `worker` | At least one, each a DNS name alone, compared in lower case (`OperatorEmailDomains`) | `ops` and `worker` do not start |
| Working hours | `idp.ops.working-hours.zone`, `.start`, `.end`, `.days` of `ops`, the zone also of `worker` | A zone is required. `HH:MM` for the start and `HH:MM` or `24:00` for the end, the start first, days as a list or ranges such as `MON-FRI` (`WorkingHours.of`) | `ops` does not start, `worker` for a zone that is no zone |
| Security mailbox | `idp.ops.security-alert-email` (`OPS_SECURITY_ALERT_EMAIL`) of `worker` | One email address (`OperatorAlertMailHandler`) | `worker` does not start |
| Rules of approvals | `idp.ops.required-approvals`, `idp.ops.max-approvers`, `idp.ops.approver-grant-cooldown`, `idp.ops.change-delay` of `ops` and `worker` | At least 1 approval, at least one approver more than the approvals, a cooldown not negative (`ApprovalRules`), and a positive delay | `ops` and `worker` do not start |
| Display name of an operator, label of a passkey | Operator change `ADD`, break-glass of the CLI, enrolment and own passkeys of `ops` | Trimmed, 1 to 80 code points, none a control, format, private-use, unassigned or separator character (`Operator.displayName`, `Operator.label`) | `422`, a refusal of the CLI |
| Email of an operator | Operator change `ADD`, break-glass of the CLI | Trimmed and lowercased, at most 254 characters, one `@` with no whitespace and no unprintable character (`Operator.email`), and the part after the last `@` exactly one of `idp.ops.operator-email-domains` (`OperatorEmailDomains`). The domain is checked for an addition and a re-enrolment on submit, at the last approval and when `worker` applies it, and by the break-glass | `422`, `422` `operator_email_domain`, a refusal of the CLI |
| Kind of an operator change | `POST /api/operator-changes` | `ADD`, `REENROL`, `REMOVE`, `GRANT_APPROVER` or `REVOKE_APPROVER`, with the display name and email of an `ADD` or the operator of the others (`OperatorChangeIncomplete`) | `400` for another kind, `422` for missing fields |
| Enrolment token | `POST /api/enrolment/options`, `POST /api/enrolment` | Any string, looked up by its SHA-256, and only while unspent, unexpired and its operator still invited | `422` alike for every case (`EnrolmentNotValid`), recorded as `operator.enrolment_refused` |
| Reason of a rejected or vetoed operator change | `POST /api/operator-changes/{id}/reject`, `POST /api/operator-changes/{id}/veto` | 1 to 500 characters after trimming (`OperatorChange`) | `422` |
| Kind of a catalog change | `POST /api/catalog-changes` | `REGISTER`, `UPDATE` or `ADD_KEY`, with the entity ID and settings, the product and settings, or the product and key it needs (`CatalogChangeIncomplete`) | `400` for another kind, `422` for missing fields |
| Settings of a product | `REGISTER`, `UPDATE` | Every field present. A name of 1 to 200 characters after trimming, an absolute `https` ACS URL without user info and fragment of at most 2,048 characters, at most 2 X.509 certificates with RSA of at least 2,048 bits or EC, one of them when requests are signed (`ProductSettings`) | `400` for a missing field or another name of an attribute or algorithm, `422` |
| Entity ID and key of a product | `REGISTER`, `ADD_KEY` | 1 to 1,024 characters without whitespace and control characters. An ECDSA P-256 public key as PEM (`ProductKey`) | `422` |
| SAML messages | `/saml/*` | See [limits.md](limits.md) and `AuthnRequestValidator`: one value per parameter, size, age, issuer, signature and ACS of a registered SP | Error page or SAML error at the ACS |

## Combinations

| Items | Rule | Otherwise |
|---|---|---|
| Idle and absolute timeout of the policy | The absolute timeout is at least the idle one | `422` |
| `before` and `beforeId` of the journal | Both or neither, a cursor is a time and an ID together | `400` |
| `targetType` and `targetId` of the journal | Both or neither | `400` |
| `from` and `until` of the journal | Each on its own, or `from` before `until` | `400` |
| Metadata that asks for signed AuthnRequests | Must carry a signing certificate | `422` |
| ACS endpoints of metadata | At least one for HTTP-POST, each index once | `422` |
| SP settings | NameID format, signed part, algorithm and attributes are independent, every combination of listed values is valid | |
| MFA of the policy | No field switches it off for `TENANT_ADMIN`, and a body that names one is refused as an unknown field | `400` |
| Email, username and role of a user | At least one of the two logins, and an email for a `TENANT_ADMIN`, checked by `Logins` and `User` and by the constraints of `users` | `422` |
| Email and display name of an operator | Each unique in lower case among operators not removed and pending or scheduled additions, checked again at the last approval and when `worker` applies it (`Operators.add`, the partial unique indexes of `operator_changes`) | `409`. An addition that went stale before its last approval stays pending, one that goes stale before `worker` applies it ends `FAILED` |
| Target of an operator change | One pending or scheduled change per operator, never a removed one, and one pending or scheduled `GRANT_APPROVER` at a time (`operator_changes_pending_target`, `operator_changes_pending_grant`) | `409`, `422` for a removed operator |

## Upload of SP metadata

`POST /api/admin/service-providers` takes the metadata.

- **Form:** `multipart/form-data` with the parts `name` and `metadata`. Another content type answers `415`, a missing part `400`. The file name and the content type of the part are never read: what the bytes are is decided by parsing them.
- **Type:** SAML 2.0 metadata of one Service Provider: XML that validates against the SAML metadata schema and whose root is one `EntityDescriptor` with an `SPSSODescriptor`. Aggregates, other roles and other formats are refused. No extension is expected, since the name is ignored.
- **Size:** 160 KiB for the whole request, held in memory and never written to disk, then at most 128 KiB for the file itself, checked before parsing. Nothing is unpacked: compressed content is not accepted.
- **Parsing:** the XML parser refuses DTDs, external entities and XInclude, so no file reaches the network or the disk.
- **A bad file:** over 160 KiB answers `413` before it is read. Over 128 KiB, malformed, invalid against the schema, carrying a DTD, or breaking the rules above answers `422` with no body and stores nothing, since a parser message may quote the content. The same EntityID twice answers `409`.
- **What stays:** the EntityID, the ACS endpoints, the signing certificates and the flag for signed requests, in the tenant schema. The file is not kept and is never served back, so nobody downloads what an admin uploaded.
