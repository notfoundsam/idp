# OWASP ASVS Level 2 map

Every Level 1 and Level 2 requirement of [OWASP ASVS 5.0.0](https://github.com/OWASP/ASVS/tree/v5.0.0_release) mapped to its control. ASVS is published under CC BY-SA 4.0. Topics below are short paraphrases, so read the standard for the exact wording.

The scope is `app`, `worker`, `ops`, `migrator`, the frontend and the production infrastructure. Level 3 requirements are out of scope.

## Status

| Status | Meaning | Count |
|---|---|---|
| Done | In merged code, proven by the named test, or by inspection where there is no behaviour to test | 174 |
| Staging | In merged code, with a part that rests on AWS Emulator or a mocked AWS provider alone, which cannot show how AWS itself behaves, such as how CloudWatch matches a pattern or whether an ALB reaches a target. The row names the check that remains on a staging environment | 7 |
| Partial | Part of the control is merged, the listed tasks finish it | 0 |
| Planned | The listed tasks build the control | 0 |
| N/A | The feature does not exist, the note says why | 67 |
| Exception | Deliberate deviation, see [Exceptions](#exceptions) | 5 |

`T17` is the issue titled `Task 17: ...`. The code reaches Level 2 when no row is Partial or Planned. A production environment reaches it once the checks of every Staging row have passed there, and each such row then turns Done. A row never turns Done on a check that has not run.

## Maintenance

A change that adds, removes or weakens a control updates its row in the same pull request. A new feature that makes an N/A row applicable changes that row too, for example a file upload, a WebSocket endpoint or OIDC.

## Exceptions

| Requirement | Deviation | Reason | Limit |
|---|---|---|---|
| V11.6.1 | `rsa-sha256` (RSASSA-PKCS1-v1_5) signs SAML messages for a Service Provider that accepts nothing else | Appendix C disallows this scheme, but many SAML products support no other | The default is an approved scheme. The legacy scheme is an explicit per-SP setting, is audited, and never uses SHA-1 |
| V11.6.1 | Passkeys may verify `RS256` signatures | Some platform authenticators offer only this algorithm | Verification only, the application never creates such signatures |
| V11.4.1 | TOTP uses HMAC-SHA-1 | RFC 6238 authenticator apps implement this function. Appendix C lists it as legacy, not disallowed | TOTP only, every other use of SHA-1 is refused |
| V11.2.2 | The tenant key and the keys below it are not replaced in place | Rotating them means wrapping every user key again and computing the blind index again, which is outside the first version | KEKs above them rotate in the KMS and move between KMS. A compromised tenant key is replaced as the [runbook](key-compromise-runbook.md) says, and `tenant_keys.version` leaves room for a second key |
| V12.3.4 | The ALBs do not verify the certificates of `app` and `ops` | An application load balancer of AWS checks no certificate of a target | The targets serve certificates of the internal CA, and their security groups admit only their ALB. Every other internal client trusts one CA alone |
| V6.3.3 | A tenant may relax MFA for the `USER` role | Customers decide this for their own workforce | MFA is on by default and cannot be relaxed for `TENANT_ADMIN`. Relaxing is audited and needs the feature `CUSTOM_POLICY`, and a tenant that does so falls outside this Level 2 claim, also after a downgrade until it resets the policy |

## V1 Encoding and Sanitization

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V1.1.1 | 2 | Done | | JSON and base64url are decoded once, before validation (`FlowApiTest`). A SAML request is URL-decoded, base64-decoded and inflated once each, then checked (`AuthnRequestValidatorTest`) |
| V1.1.2 | 2 | Done | T31 | Encoding at the sink: mail templates, jOOQ, the SAML form and the attribute values of an assertion (`SamlPagesTest`, `ResponseBuilderTest`). The SPA puts every value into the DOM through Vue interpolation, as text (`admin.test.ts`), and lint forbids the sinks that take HTML (`lint.test.ts`) |
| V1.2.1 | 1 | Done | T31 | HTML mail and the SAML form are escaped (`MailTemplatesTest`, `SamlPagesTest`, `SsoApiTest`). The SPA shows markup from the API as text (`admin.test.ts`) and has no `v-html`, `innerHTML` or `document.write` (`lint.test.ts`) |
| V1.2.2 | 1 | Done | T27 | Mail links are `https` and built from the stored tenant host, never from a request (`RecoveryMailTest`). ACS URLs must be absolute `https` without user info or fragment, so `javascript:` and `data:` are refused (`ServiceProviderTest`, `MetadataImporterTest`). The sales contact `idp.sales-contact`, which the console puts into a link, is blank or an `https:` link with a host or a `mailto:` link with an address, else `app` does not start (`SalesContactTest`, `AdminEntitlementsApiTest`), and the console checks the prefix again before it links it (`salesLinkOf` in `entitlements.test.ts`, `hub.test.ts`, `plan.test.ts`) |
| V1.2.3 | 1 | Done | T31 | JSON comes only from the serializer (`FlowContractTest`). The frontend sends bodies only through `JSON.stringify` in the API client, where a value with quotes or markup stays one string (`client.test.ts`), and builds no script or JSON by hand |
| V1.2.4 | 1 | Done | T4, T5, T43 | jOOQ binds every value, DDL identifiers derive only from a tenant UUID (`TenantIsolationTest`). CodeQL fails a pull request with SQL built from input or by concatenation (`codeql.yml`, `code-scanning.test.mjs`) |
| V1.2.5 | 1 | N/A | | The application starts no OS processes |
| V1.2.6 | 2 | N/A | | No LDAP |
| V1.2.7 | 2 | N/A | | No XPath is built from input, OpenSAML reads the object model |
| V1.2.8 | 2 | N/A | | No LaTeX |
| V1.2.9 | 2 | N/A | | Regular expressions are constants, input never becomes a pattern |
| V1.3.1 | 1 | N/A | | No rich text input |
| V1.3.2 | 1 | Done | T31 | The backend has no `eval` or SpEL, CSP without `unsafe-eval` covers the SPA, and lint forbids `eval`, `new Function` and strings run by timers (`lint.test.ts`) |
| V1.3.3 | 2 | Done | | Control characters are stripped from mail (`MailTemplatesTest`). RelayState is limited to 1 KiB and HTML-escaped in the form to the ACS (`AuthnRequestValidatorTest`, `SamlPagesTest`, `SsoApiTest`) |
| V1.3.4 | 2 | N/A | | No user-supplied SVG |
| V1.3.5 | 2 | N/A | | No user-supplied Markdown, CSS or XSL |
| V1.3.6 | 2 | N/A | | No request goes to a user-supplied URL: SP metadata comes from a file, KMS addresses from configuration |
| V1.3.7 | 2 | Done | T12 | Mail templates are files in the jar, input only fills values (`MailTemplatesTest`) |
| V1.3.8 | 2 | N/A | | No JNDI lookups |
| V1.3.9 | 2 | Done | T11 | Valkey keys hold a tenant ID and an HMAC of the IP, never raw input (`ThrottleTest`) |
| V1.3.10 | 2 | N/A | | No format string comes from input |
| V1.3.11 | 2 | Done | T12 | Mail fields go through `MimeMessageHelper`, control characters are removed (`MailTemplatesTest`) |
| V1.4.1 | 2 | N/A | | JVM and JavaScript are memory safe, the application has no native code of its own |
| V1.4.2 | 2 | Done | T36 | Every numeric input has its range in the contract and on the server, and a number past its type answers `400` instead of wrapping (`AdminPolicyApiTest`, `AdminAuditApiTest`). See [input-validation.md](input-validation.md) |
| V1.4.3 | 2 | N/A | | Garbage-collected runtimes |
| V1.5.1 | 1 | Done | T30 | XML parsers refuse DTDs and external entities, with negative tests. The parser of metadata and AuthnRequests refuses DTDs, external entities and XInclude (`MetadataImporterTest`, `AuthnRequestValidatorTest`). Elements deeper than 100 levels or with more than 200 attributes are refused (`AuthnRequestValidatorTest`, `MetadataImporterTest`). `ops` parses no XML, and refuses a body over 64 KiB before it reads it (`OpsLoginTest`) |
| V1.5.2 | 2 | Done | T8 | Jackson binds fixed types without default typing, no Java serialization (`OutboxDispatcherTest`) |

## V2 Validation and Business Logic

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V2.1.1 | 1 | Done | T36 | [input-validation.md](input-validation.md) defines the rules of every input and the answer to a broken one, and the OpenAPI contracts carry their types, formats, enums, ranges and list sizes, checked against the controllers by the contract tests (`FlowContractTest`, `AccountContractTest`, `AdminContractTest`, `OpsContractTest`) |
| V2.1.2 | 2 | Done | T36 | The same document lists the combinations: the timeouts of the policy, the halves of a journal cursor and target, signed requests and their certificate, the ACS endpoints of metadata, and states that SP settings combine freely |
| V2.1.3 | 2 | Done | T23 | `docs/security/limits.md` lists per-user and global limits |
| V2.2.1 | 1 | Done | T32, T34, T36 | Every input is checked on the server by the rules of [input-validation.md](input-validation.md): domain types validate themselves (`TenantTest`, `SubdomainTest`, `TenantRequestTest`, `TenantPolicyTest`, `ServiceProviderTest`, `MetadataImporterTest`, `OperatorTest`, `OperatorChangeTest`), and every API refuses malformed input (`FlowApiTest`, `AccountApiTest`, `AdminUsersApiTest`, `AdminPolicyApiTest`, `AdminServiceProvidersApiTest`, `AdminAuditApiTest`, `OpsApiTest`, `OperatorOpsApiTest`, `OpsLoginTest`) |
| V2.2.2 | 1 | Done | T32, T34, T36 | Validation lives in the domain and the audience on the server, and checks of the frontend are a convenience only, by inspection and [input-validation.md](input-validation.md) |
| V2.2.3 | 2 | Done | T34, T36 | The policy is checked as a combination: an idle timeout longer than the absolute one is refused (`TenantPolicyTest`, `AdminPolicyApiTest`). Half a cursor or half a target of the journal answers `400` (`AdminAuditApiTest`), and metadata that wants signed requests without a certificate is refused (`MetadataImporterTest`). SP settings have no dependent values, see [input-validation.md](input-validation.md) |
| V2.3.1 | 1 | Done | T23 | `AuthFlow` decides the next step and refuses any other (`AuthFlowTest`), the API cannot skip one (`FlowApiTest`) |
| V2.3.2 | 2 | Done | T23 | The limits from `docs/security/limits.md` are enforced (`LoginLimitsTest`, `LoginThrottleConfigTest`, `SessionsTest`), the user limit of the plan too, also for parallel invitations (`IdentityServiceTest`, `AdminEntitlementsApiTest`). Operators submit and approve tenant requests and operator changes only inside the working hours of `ops`, from the UI and the CLI alike, and otherwise get 409 with the next opening, while rejecting, cancelling, vetoing and the break-glass work at any hour; each command of `operator` is listed as one or the other (`WorkingHoursTest`, `OpsWorkingHoursTest`, `OpsCliTest`, `ArchitectureRulesTest`) |
| V2.3.3 | 2 | Done | T8, T11, T13 | One transaction per operation, with state and event together (`BusDecoratorsTest`, `OutboxDispatcherTest`, `VersionedUpdateTest`). The last approval of a tenant request applies it in its own transaction, and of two concurrent approvals one fails and changes nothing (`TenancyServiceTest`, `OpsApiTest`) |
| V2.3.4 | 2 | Done | T23, T24 | Invitation, reset and email change tokens and recovery codes are consumed by a conditional delete (`IdentityServiceTest`, `AccountRecoveryTest`, `TotpServiceTest`), TOTP steps by a conditional update (`TotpServiceTest`), flow steps by a lease and a version (`FlowApiTest`, `SessionsTest`) |
| V2.4.1 | 2 | Done | T40, T41 | The throttle decorator, the limits of the login and the SAML filter are merged (`ThrottleTest`, `LoginLimitsTest`, `SamlThrottleFilterTest`). A signed-in user is limited per user on each way to guess a credential, and an admin on invitations and their resends (`SessionLimitsTest`). Switching them off with `THROTTLE_ENABLED=false` or raising them with `THROTTLE_MULTIPLIER`, which only the local environment and e2e do, is refused in the `prod` profile, and the multiplier in the `staging` one, where a load test may switch them off (`ThrottleApplicationTest`). Production runs `prod` (`app.tftest.hcl`). In front of them the WAF of CloudFront limits each client address, all requests and those of `app` apart, with a `429` (`edge.tftest.hcl`, `docs/security/limits.md`), and the ALB takes only requests that passed it |

## V3 Web Frontend Security

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V3.2.1 | 1 | Done | | The API answers JSON with `nosniff` and a closed CSP (`ResponseHeadersTest`, `OpsApiTest`), and an unknown API path of `ops` never falls back to its pages (`OperatorPagesTest`). SAML pages are `text/html` with a charset, `nosniff` and a CSP of their own (`SsoApiTest`, `ResumeApiTest`). Uploaded files are never served |
| V3.2.2 | 1 | Done | T31 | Vue interpolation only: lint forbids `v-html`, `innerHTML`, `insertAdjacentHTML` and `document.write` (`lint.test.ts`) |
| V3.3.1 | 1 | Done | T23 | Every cookie is `Secure` (`ResponseHeadersTest`) |
| V3.3.2 | 2 | Done | T23 | The session cookie is `SameSite=Lax`, the flow and CSRF cookies `SameSite=Strict` (`SessionCookieTest`, `FlowCookieTest`, `CsrfCookieTest`, `ResponseHeadersTest`) |
| V3.3.3 | 2 | Done | T23 | Every cookie uses `__Host-` (`ResponseHeadersTest`) |
| V3.3.4 | 2 | Done | T22 | The session cookie is `HttpOnly` and travels only in `Set-Cookie` (`SessionCookieTest`) |
| V3.4.1 | 1 | Done | T40 | HSTS with one year and `includeSubDomains` on every response of `app` and `ops` (`ResponseHeadersTest`, `OpsApiTest`) and of the static files in `infra/web/security-headers.json` (`render-nginx.test.mjs`), which the response headers policy of `modules/edge` sets from the same file on every behavior of S3 (`edge.tftest.hcl`) |
| V3.4.2 | 1 | Done | T23 | The API is same-origin and sends no CORS headers (`ResponseHeadersTest`) |
| V3.4.3 | 2 | Done | T31, T40 | CSP with `object-src 'none'` and `base-uri 'none'` on the API (`ResponseHeadersTest`). The SAML form runs one script by a nonce drawn per page (`SamlPagesTest`, `ResumeApiTest`). The static files allow only their own origin and close `object-src`, `base-uri`, `form-action` and `frame-ancestors` (`render-nginx.test.mjs`), in nginx and in the response headers policy that every behavior of S3 in `modules/edge` uses (`edge.tftest.hcl`). `ops` serves the pages of its UI from its jar with the same policy, compared with `infra/web/security-headers.json`, and the API keeps its closed one (`OperatorPagesTest`). The pages work within it: every e2e test fails on a violation reported in any page it opened, through the auto fixture of `frontend/e2e/support/test.ts`, which `csp.spec.ts` proves and which ESLint makes every spec import. Unit tests of the overlays find no `<style>` element, and ESLint refuses a static `style` attribute and the parts of Reka UI that create `<style>` elements (`lint.test.ts`) |
| V3.4.4 | 2 | Done | T40 | `nosniff` on every response of `app` and `ops` (`ResponseHeadersTest`, `OpsApiTest`) and of the static files, in nginx (`render-nginx.test.mjs`) and in the response headers policy of every behavior of S3 in `modules/edge` (`edge.tftest.hcl`) |
| V3.4.5 | 2 | Done | T40 | `Referrer-Policy` on every response of `app` and `ops` (`ResponseHeadersTest`, `OpsApiTest`) and of the static files, in nginx (`render-nginx.test.mjs`) and in the response headers policy of every behavior of S3 in `modules/edge` (`edge.tftest.hcl`) |
| V3.4.6 | 2 | Done | T40 | `frame-ancestors 'none'` on every response of `app` and `ops` (`ResponseHeadersTest`, `OpsApiTest`) and of the static files, in nginx (`render-nginx.test.mjs`) and in the response headers policy of every behavior of S3 in `modules/edge` (`edge.tftest.hcl`) |
| V3.5.1 | 1 | Done | T23, T30 | An anti-forgery token derived from the session guards every unsafe call of a live session (`SessionGuardsTest`, `CsrfCookieTest`). In `ops` Spring Security checks the `__Host-csrf` cookie echoed in `X-CSRF-Token` for every unsafe call of an operator session, the step-up login and the logout included, and a login gets a new token (`OpsLoginTest`, `OpsContractTest`) |
| V3.5.2 | 1 | N/A | | Sensitive calls rely on tokens, not on CORS preflight |
| V3.5.3 | 1 | Done | T34, T36 | State changes of the login use `POST` (`FlowContractTest`). The SAML resume is a `GET`, because the login page ends by navigating there, so it acts only with the session and the `SameSite=Strict` cookie of the browser that began the request (`ResumeApiTest`). The account, admin and `ops` APIs change state only with `POST`, `PUT` and `DELETE`, every `GET` of their contracts reads, and the contract tests hold each controller to the method of its operation (`AccountContractTest`, `AdminContractTest`, `OpsContractTest`) |
| V3.5.4 | 2 | Done | T40, T41 | Each tenant has its own host (`TenantFilterTest`), `ops` answers on its own host only, the relying party of every operator passkey (`OpsLoginTest`), behind the internal ALB alone (`app.tftest.hcl`). Login and console are one application that shares the session of its tenant host, and the edge serves both from it (`edge.tftest.hcl`) |
| V3.5.5 | 2 | Done | T31 | No `postMessage` listeners: lint forbids `addEventListener('message')` and `onmessage` (`lint.test.ts`) |
| V3.7.1 | 2 | Done | T31 | The pages are Vue 3 and standard Web APIs, WebAuthn for passkeys, with no Flash, ActiveX, Silverlight, Java applets or other plugins, by inspection. `object-src 'none'` in the CSP of the static files and of the API refuses any plugin content (`render-nginx.test.mjs`, `edge.tftest.hcl`, `ResponseHeadersTest`) |
| V3.7.2 | 2 | Done | | The only automatic cross-host navigation goes to a registered ACS URL. ACS URLs are registered from metadata as `https` only (`MetadataImporterTest`). An ACS a request names counts only as registered, and an error or a Response goes there under a `form-action` limited to it, otherwise to an error page (`AuthnRequestValidatorTest`, `SsoApiTest`, `ResumeApiTest`) |

## V4 API and Web Service

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V4.1.1 | 1 | Done | T31, T42 | Every JSON body, the SAML metadata and the SAML pages name their charset (`ResponseHeadersTest`, `OpsApiTest`, `MetadataApiTest`, `ResumeApiTest`). The static files get their `Content-Type` from one table in `infra/web/content-types.mjs`, with `charset=utf-8` for HTML, JS, CSS, JSON, SVG and text: nginx serves only its types (`render-nginx.test.mjs`, `make smoke`), and the release sets them on every object in S3 and refuses a file without one (`release-assets.test.mjs`, `s3.test.mjs`) |
| V4.1.2 | 2 | Done | T40 | Only the pages of S3 redirect to HTTPS: `/login/*`, `/console/*`, `/` and the links of the mails. `/api/*` and `/saml/*` refuse plain HTTP, and the ALB has no listener for it (`edge.tftest.hcl`) |
| V4.1.3 | 2 | Staging | T40 | `app` trusts one configured header, `CloudFront-Viewer-Address`, and ignores `X-Forwarded-For` and a malformed or missing value (`ClientIpTest`, `ThrottleApplicationTest`). The `prod` profile refuses an empty `CLIENT_IP_HEADER` and the headers a proxy appends to. CloudFront generates it through the origin request policy of `app`, overwrites the origin header `X-Origin-Verify`, and the ALB takes only CloudFront with that header (`edge.tftest.hcl`). Proving on staging that a value sent by the client does not reach `app` remains |
| V4.2.1 | 2 | Done | T39, T40 | The public ALB drops invalid header fields and uses the `strictest` desync mitigation (`network.tftest.hcl`) |
| V4.3.1 | 2 | N/A | | No GraphQL |
| V4.3.2 | 2 | N/A | | No GraphQL |
| V4.4.1 | 1 | N/A | | No WebSocket |
| V4.4.2 | 2 | N/A | | No WebSocket |
| V4.4.3 | 2 | N/A | | No WebSocket |
| V4.4.4 | 2 | N/A | | No WebSocket |

## V5 File Handling

SP metadata import is the only file upload.

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V5.1.1 | 2 | Done | T36 | [input-validation.md](input-validation.md) describes the only upload, SP metadata: SAML metadata of one SP whatever the file name or part type, 160 KiB for the form and 128 KiB for the file, nothing unpacked, `413` or `422` with no body for a bad file, and the file itself is neither kept nor served |
| V5.2.1 | 1 | Done | T27 | Metadata over 128 KiB is refused before parsing (`MetadataImporterTest`) |
| V5.2.2 | 1 | Done | T27 | Content must be one `EntityDescriptor` with an SP role that validates against the SAML metadata schema (`MetadataImporterTest`) |
| V5.2.3 | 2 | N/A | | Compressed files are not accepted. SAML DEFLATE limits are under V15.2.2 |
| V5.3.1 | 1 | N/A | | Uploads are parsed into the database, no file lands in a served folder |
| V5.3.2 | 1 | Done | T36 | The erasure journal builds paths from IDs and refuses any other name (`FileErasureJournalTest`, `S3ErasureJournalEmulatorTest`). Metadata import takes the content only and has no parameter for a file name (`FederationService`), and the upload endpoint never reads the file name of the form, so it reaches neither the SP nor the journal (`AdminServiceProvidersApiTest`) |
| V5.4.1 | 2 | Done | T27 | Metadata downloads use the fixed name `idp-metadata.xml` in `Content-Disposition`, whatever the request holds (`MetadataApiTest`) |
| V5.4.2 | 2 | N/A | | Served file names are constants, mail has no attachments |
| V5.4.3 | 2 | N/A | | No untrusted file is served back to anyone |

## V6 Authentication

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V6.1.1 | 1 | Done | T23 | `docs/security/authentication.md` covers rate limits and malicious lockout |
| V6.1.2 | 2 | Done | T23 | Context-specific words are refused (`PasswordPolicyTest`) and listed in the same document |
| V6.1.3 | 2 | Done | T23 | The same document lists every pathway with its strength |
| V6.2.1 | 1 | Done | T33 | At least 8 characters (`PasswordPolicyTest`). The login pages that set a password and the change of password in the console recommend 15 characters (`App.test.ts`, `console.test.ts`, `login.spec.ts`, `account.spec.ts`) |
| V6.2.2 | 1 | Done | T32 | Users change their password in the account area under the password policy (`AccountApiTest`) |
| V6.2.3 | 1 | Done | T32 | The change requires the current password, and a wrong one counts as a guess with the delay of a login and is audited (`AccountApiTest`) |
| V6.2.4 | 1 | Done | T18 | Top passwords are refused (`PasswordPolicyTest`, `BannedPasswordsTest`) |
| V6.2.5 | 1 | Done | T18 | No composition rules (`PasswordPolicyTest`) |
| V6.2.6 | 1 | Done | T31 | Every password field of the login has `type=password`, without a reveal (`App.test.ts`, `login.spec.ts`) |
| V6.2.7 | 1 | Done | T31 | Nothing blocks paste, and the fields carry `autocomplete` `current-password` or `new-password` with the login beside them for password managers. `login.spec.ts` pastes both kinds from the clipboard |
| V6.2.8 | 1 | Done | T18 | The password is verified exactly as received (`PasswordHasherTest`) |
| V6.2.9 | 2 | Done | T18 | Up to 128 characters are accepted (`PasswordPolicyTest`) |
| V6.2.10 | 2 | Done | T34 | A credential has no expiry (`PasswordCredential`), and the policy offers none: it has no such field, and the admin API refuses a body that sets one (`TenantPolicyTest`, `AdminPolicyApiTest`) |
| V6.2.11 | 2 | Done | T18 | Context-specific words are refused (`PasswordPolicyTest`, `PasswordServiceTest`) |
| V6.2.12 | 2 | Done | T18 | Breached passwords are refused using an offline list (`PasswordPolicyTest`, `BannedPasswordsTest`) |
| V6.3.1 | 1 | Done | T23 | Growing delay and attempt counters in Postgres, which hold without the throttle (`PasswordServiceTest`, `TotpServiceTest`, `LoginLimitsTest`), and limits by address and tenant (`LoginLimitsTest`, `LoginThrottleConfigTest`) |
| V6.3.2 | 1 | Done | T14, T17 | Seed accounts exist only in the `local` profile (`LocalSeedTest`), the first admin is invited (`TenantProvisioningProcessTest`) |
| V6.3.3 | 2 | Exception | T34 | MFA by default, a passkey with user verification counts as MFA, and every new tenant stores this policy (`AuthFlowTest`, `TenantPolicyTest`, `SessionsTest`). An admin relaxes it only for `USER`, after a fresh login, and the change is audited. No field relaxes it for `TENANT_ADMIN`, and an admin still enrolls a second factor under a relaxed policy (`SessionsTest`, `AdminPolicyApiTest`). A user cannot remove the last factor the policy asks for (`TotpServiceTest`, `PasskeyServiceTest`, `AccountApiTest`). Saving a policy needs the feature `CUSTOM_POLICY`, and a reset to the defaults, open on every plan, turns MFA back on. A policy saved before a downgrade keeps applying until that reset (`SessionsTest`, `AdminPolicyApiTest`, `AdminEntitlementsApiTest`). Operators of `ops` log in with a discoverable passkey with user verification alone, of the host of `ops`, and have no password (`OpsLoginTest`, `OperatorsServiceTest`). See [Exceptions](#exceptions) |
| V6.3.4 | 2 | Done | T23 | Every session starts from `AuthFlow`, and `docs/security/authentication.md` lists every pathway |
| V6.4.1 | 1 | Done | T24 | Invitations are random, short-lived and one-time (`InvitationTest`, `IdentityServiceTest`), and the first password is chosen by the user under the password policy (`RecoveryCommandsTest`, `RecoveryApiTest`). The enrolment link of an operator carries 256 random bits, stored as SHA-256, ends with the invitation after 72 hours, opens no later invitation of the same operator, and enrolling a passkey spends every link of the invitation (`OperatorsServiceTest`, `OpsLoginTest`). The link goes only to an address in one of the corporate domains of `idp.ops.operator-email-domains`, matched exactly, which `ops`, the CLI and `worker` refuse to start without, checked when an `ADD` is submitted, again when it applies, and by `break-glass-add` (`OperatorChangesTest`, `OperatorOpsApiTest`, `OpsCliTest`, `OpsApplicationTest`) |
| V6.4.2 | 1 | N/A | | No password hints or secret questions |
| V6.4.3 | 2 | Done | T24 | A reset never opens a session, and the next login still asks for the second factor (`RecoveryApiTest`, `RecoveryCommandsTest`) |
| V6.4.4 | 2 | Done | T34 | A lost factor comes back only through an admin's MFA reset, which needs a login at most 10 minutes old, ends the user's sessions in the same transaction and is audited, and the user enrolls again (`AdminUsersApiTest`, `AccountRecoveryTest`, `RecoveryApiTest`). An only admin goes through the [runbook](tenant-admin-recovery-runbook.md) (`ReinviteAdminHandlerTest`) |
| V6.5.1 | 2 | Done | T19 | TOTP codes and recovery codes work once (`TotpServiceTest`) |
| V6.5.2 | 2 | Done | T19 | Recovery codes have 128 bits of entropy and are stored as SHA-256 (`RecoveryCodeTest`, `TotpServiceTest`), and no table holds one as issued (`PlaintextAtRestTest`) |
| V6.5.3 | 2 | Done | T19 | Codes and seeds come from a CSPRNG (`RecoveryCodeTest`, `TotpCredentialTest`) |
| V6.5.4 | 2 | Done | T19 | Recovery codes carry 128 bits of entropy (`RecoveryCodeTest`) |
| V6.5.5 | 2 | Done | T19 | TOTP step of 30 seconds (`TotpCredentialTest`), the tolerance is in `docs/security/authentication.md` |
| V6.6.1 | 2 | N/A | | No SMS or phone authentication |
| V6.6.2 | 2 | N/A | | No out-of-band factor, mail links serve recovery only |
| V6.6.3 | 2 | N/A | | No out-of-band factor |
| V6.8.1 | 2 | N/A | | Neither `app` nor `ops` trusts an identity provider: operators log in to `ops` with passkeys of its own |
| V6.8.2 | 2 | Done | T30 | The IdP checks the signature of a request against the certificates of its SP, requires one where the SP signs, and refuses SHA-1 and wrapped signatures. A certificate in `KeyInfo` is never trusted (`AuthnRequestValidatorTest`). The release smoke test trusts only the certificates of the metadata too (`saml.test.mjs`) |
| V6.8.3 | 2 | Done | T30 | A request ID is kept per SP for as long as its IssueInstant is accepted, and a repeat is refused (`SamlRequestsTest`, `SsoApiTest`) |
| V6.8.4 | 2 | Done | T30 | The IdP states the authentication context and `AuthnInstant` of the session the user logged in with, and a session that does not meet the requested context gets no Response (`ResponseBuilderTest`, `ResumeApiTest`, `SamlInteropTest`) |

## V7 Session Management

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V7.1.1 | 2 | Done | T22 | `docs/security/sessions.md` justifies timeouts against NIST SP 800-63B |
| V7.1.2 | 2 | Done | T22 | The same document defines concurrent sessions, the limit holds (`SessionsTest`) |
| V7.1.3 | 2 | Done | | [sessions.md](sessions.md) covers the IdP session and SP sessions, `SessionNotOnOrAfter`, and what the missing Single Logout means for revoking access |
| V7.2.1 | 1 | Done | T22 | `resolveSession` checks tokens on the backend (`SessionsTest`, `SessionFilterTest`) |
| V7.2.2 | 1 | Done | T22 | Tokens are generated per session (`SessionsTest`) |
| V7.2.3 | 1 | Done | T22 | Reference tokens with 256 bits from a CSPRNG, not UUIDs (`SsoSessionTest`) |
| V7.2.4 | 1 | Done | T22 | A new token on login and on re-authentication (`SessionsTest`). `ops` moves its session to a new id on every login, the step-up included, and a login of another operator starts a new session (`OpsLoginTest`) |
| V7.3.1 | 2 | Done | T22, T34 | Idle timeout from tenant policy (`SessionsTest`, `SsoSessionTest`). An admin sets it from 5 minutes to the 1 hour of AAL2 and no further (`TenantPolicyTest`, `AdminPolicyApiTest`), and the database holds every stored policy to the same bounds (`PolicyBoundsMigrationTest`), see `docs/security/sessions.md`. A reset brings back the 30 minutes of a new tenant (`SessionsTest`, `AdminPolicyApiTest`). A session of `ops` ends after 30 idle minutes (`application.yml` of `ops`) |
| V7.3.2 | 2 | Done | T22, T34 | Absolute timeout from tenant policy, a continued session keeps its login time (`SessionsTest`, `SsoSessionTest`). An admin sets it up to the 24 hours of AAL2 and no further, and a tighter one ends older sessions at once (`TenantPolicyTest`, `AdminPolicyApiTest`). The database holds every stored policy to the same bounds (`PolicyBoundsMigrationTest`). A timeout saved before a downgrade keeps applying, and a reset brings back the 12 hours of a new tenant (`AdminEntitlementsApiTest`, `SessionsTest`). A session of `ops` ends 12 hours after its login, and a step-up keeps that end (`OpsLoginTest`) |
| V7.4.1 | 1 | Done | T32 | Logout revokes the session on the server, and a replayed token opens nothing (`AccountApiTest`, `SessionsTest`). A logout of `ops` invalidates the HTTP session and clears the CSRF cookie (`OpsLoginTest`) |
| V7.4.2 | 1 | Done | T34 | A blocked user is refused on the next request, and the admin's block ends their sessions and logins in progress in the same transaction. Erasing a user deletes their sessions and flows with the row (`AdminUsersApiTest`, `SessionsTest`, `SessionFilterTest`). Every request of `ops` reads the operator's row, so a session ends with 401 at once when its operator is removed or re-enrolled (`OpsLoginTest`, `OperatorsServiceTest`, `OperatorOpsApiTest`). A re-enrolment reads the time only once the passkeys are gone, so a login that held one of them ends too, and an enrolment ends every session from before it (`OperatorChangesTest`, `OperatorsServiceTest`). Removing a passkey ends every other session of the operator, and the session it was removed from moves to a new id. Every write of a session checks it against the operator's row again in its own transaction and holds the row, for update when it adds or removes an own passkey, so a session that ends meanwhile gets 401, changes nothing and is not kept (`OperatorOpsApiTest`, `OpsApiTest`). A session dropped by another of its requests while it removed a passkey stays dropped, as after a logout (`OpsSessionsTest`) |
| V7.4.3 | 2 | Done | T32 | A password reset ends every session of the user (`RecoveryCommandsTest`, `RecoveryApiTest`). After a factor change the fresh login lets the user end the other sessions at once, and a password change ends them in the same step when asked (`AccountApiTest`) |
| V7.4.4 | 2 | Done | T33 | Every page of the console shares the layout with the logout button, only the page shown after a logout has none (`console.test.ts`, `account.spec.ts`) |
| V7.4.5 | 2 | Done | T34 | Admins end the sessions of one user or of the whole tenant, their own too, and each end is audited (`AdminUsersApiTest`) |
| V7.5.1 | 2 | Done | T32 | The bus refuses a message marked `RequiresFreshAuthentication` after 10 minutes (`FreshAuthenticationTest`, `SessionGuardsTest`), asking to change the email carries that mark and only a flow with `reauthenticate` refreshes it (`RecoveryApiTest`). So does every message that adds, removes or renews a factor, while a password change asks for the current password instead (`AccountApiTest`). An admin needs it to invite a user, change a role, reset MFA or erase a user (`AdminUsersApiTest`), and to register, reconfigure or remove a Service Provider, assign users to one or complete a key rotation (`AdminServiceProvidersApiTest`). An operator adds a passkey, and gets its options, only after a passkey login at most 10 minutes old, which a repeated login in the same session refreshes; removing a passkey takes no fresh login and refreshes none (`OperatorOpsApiTest`, `OpsContractTest`) |
| V7.5.2 | 2 | Done | T32, T33 | Users list their sessions and end one or all others only after a login at most 10 minutes old (`AccountApiTest`, `SessionsTest`). The console lists them with the current one marked, ends them, and sends an older login to `/login/?reauthenticate` (`console.test.ts`, `account.spec.ts`) |
| V7.6.1 | 2 | Done | T30 | An assertion states `SessionNotOnOrAfter` as the absolute end of the IdP session (`ResponseBuilderTest`, [sessions.md](sessions.md)). `ops` is no relying party: its operators log in with passkeys of its own |
| V7.6.2 | 2 | Done | | Sessions start only from a user action: SSO is SP-initiated, IdP pages cannot be framed. An AuthnRequest starts a flow only once the browser is back on the IdP host, and a live session counts only where it meets `ForceAuthn` and `RequestedAuthnContext`, checked again before the Response (`SsoApiTest`, `ResumeApiTest`) |

## V8 Authorization

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V8.1.1 | 1 | Done | T34 | [authorization.md](authorization.md) defines the function rules of every role and the operator, the approval of tenant requests among them, and the data each reaches. Approving needs the approver flag of the operator on top of the permission of `Operator`, which `operators` checks as data (`OperatorChangesTest`, `OpsApiTest`) |
| V8.1.2 | 2 | Done | T34 | The same document defines which fields each role and the operator read, and `ArchitectureRulesTest` keeps context types out of responses |
| V8.2.1 | 1 | Done | T15, T30, T32, T34, T36, T37 | The bus denies by default (`BusDecoratorsTest`, `ArchitectureRulesTest`, `FailureResponsesTest`), and each public login message is listed in `ArchitectureRules`. The admin audience grants its messages, the policy, the SPs, the signing keys and the journal too, to `TENANT_ADMIN` only (`AdminUsersApiTest`, `AdminPolicyApiTest`, `AdminServiceProvidersApiTest`, `AdminAuditApiTest`), and an ordinary user gets `403` from it in the browser (`admin-users.spec.ts`, `admin-sp.spec.ts`). The operator audience grants its messages to `Operator` and `OperatorCli` only: a role without the permission is denied (`OpsBusTest`). A tenant, a change of its entitlements and a re-invite of its admin take effect only after N approvals by approvers other than the author, each approving once, and only `Operator` approves or rejects, never the CLI role (`TenantRequestTest`, `TenancyServiceTest`, `OpsApiTest`, `OpsBusTest`, `acceptance.spec.ts`). Only an active operator marked as an approver approves a request or an operator change, a flag checked in `operators` on the operator's held row, since a role cannot carry data; any other gets `403` with `approver_required`, recorded as `access.approver_required`, while it still submits and rejects (`OperatorChangesTest`, `OperatorsServiceTest`, `OpsApiTest`, `OperatorOpsApiTest`, `OpsContractTest`, `ops-operators.spec.ts`). An approval counts only while its operator is an active approver and made it after the operator's sessions last ended and after it became an approver, so one made before a removal, a re-enrolment, a removed passkey or a lost flag stays void, even once the operator enrols again or the flag comes back, for requests and operator changes alike, and the operator approves again in its place; `OperatorsService.countsApproval` is that rule for the approvals `tenancy` keeps, and a removal takes the flag (`OperatorTest`, `TenantRequestTest`, `TenancyServiceTest`, `OperatorChangeTest`, `OperatorChangesTest`, `OperatorsServiceTest`, `OpsApiTest`, `DatabaseRolesTest`, `OperatorTablesMigrationTest`). An approval checks its session against the operator's row again in its own transaction and holds the row until it commits, and a re-enrolment reads the clock only once it holds the row, so no approval lands between a re-enrolment, a removal or a removed passkey and their commit (`OperatorsServiceTest`, `OperatorChangesTest`, `OpsApiTest`). A pending request is cancelled only by its author or, when the CLI submitted it, by any run of the CLI, and the request and the journal name each run (`TenantRequestTest`, `TenancyServiceTest`, `OpsCliTest`). The local approver runs in the local profile alone (`LocalApproverTest`). An operator is an account of `ops` named by its id, which the requests, their approvals and the journal store, so an address changed or invited at a tenant names no operator (`OpsLoginTest`, `OpsApiTest`). Who is an operator changes only by an operator change, which adds, re-enrols or removes one after N approvals by active approvers other than its author and its target, each approving once; only `Operator` submits, approves or rejects one, never the CLI role, which only reads the operators (`OperatorChangeTest`, `OperatorChangesTest`, `OperatorOpsApiTest`, `OpsBusTest`, `OpsCliTest`). The last approval changes no operator: it schedules the change `idp.ops.change-delay` later, 24 hours unless set and never zero, records `operator_change.scheduled` and leaves an event for that moment, and a scheduled change is no longer rejected or cancelled. `worker` applies it in one transaction once due, holding the change, the counted approvers, the target and the advisory lock of the break-glass in that order, after checking the approvals, the target, the domain of an addition, the cap and the cooldown again, and records `operator_change.applied` under the last approver with `applied_by: worker` as the only role besides `ops` that writes the operator journal; a change whose approvals went void, whose target moved on, or that a rule now refuses becomes `FAILED` with its reason in a transaction of its own, recorded as `operator_change.failed`, while a change no longer scheduled at its version is left alone, and anything else is retried. An event that dies leaves the change scheduled until a veto clears it (`OperatorChangeTest`, `OperatorChangesTest`, `OperatorChangeDueHandlerTest`, `OperatorTablesMigrationTest`, `WorkerApplicationTest`, `OperatorOpsApiTest`, `OpsApproverChangesTest`, `OpsApplicationTest`, `app.tftest.hcl`, `ops-operators.spec.ts`). Until `worker` applies it, any active operator but its target vetoes a scheduled change at any hour, its author and approvers included and the CLI role never (`operators.veto`), with a reason of 1 to 500 characters that stays in the change and never in the journal; the veto holds the change's row, makes it `VETOED` for good, moves its version, frees its target and names and is recorded as `operator_change.vetoed`, so of a veto and an apply only the first wins and the other is refused with 409 or does nothing, and a change that is not scheduled answers 409. The target is refused before the row is held, so its own held row cannot deadlock with an apply (`OperatorChangeTest`, `OperatorChangesTest`, `OperatorChangeDueHandlerTest`, `OperatorOpsApiTest`, `OpsWorkingHoursTest`, `OpsBusTest`, `OpsCliTest`, `OpsContractTest`, `ArchitectureRulesTest`). A re-invite of a tenant's admin waits the same way, while a new tenant and an entitlement change still apply with their last approval: the last approval of a re-invite, refused already while the tenant is not active, records `tenant_request.scheduled` and leaves `tenant_request.due` for `idp.ops.change-delay` later. `worker` holds the request, counts its approvals again through `OperatorsService.countsApproval` and checks that the tenant is still active, then publishes the re-invite and records it under the last approver with `applied_by: worker` in the operator journal, never in the tenant's; otherwise the request becomes `FAILED` with its reason in a transaction of its own, only while still scheduled at its version, loses its contact and is recorded as `tenant_request.failed`. Any active operator vetoes a scheduled re-invite at any hour, its author and approvers included and the CLI role never (`tenants.veto`), with a reason of 1 to 500 characters that stays in the request; the veto holds the request's row, erases its contact and is recorded as `tenant_request.vetoed`, so of a veto and an apply only the first wins, and a request that is not scheduled answers 409. The answers show the domain of the contact until it is erased, never the contact (`TenantRequestTest`, `TenantRequestsTest`, `TenancyServiceTest`, `TenantRequestDueHandlerTest`, `ReinviteAdminHandlerTest`, `LocalApproverTest`, `DatabaseRolesTest`, `OpsApiTest`, `OpsAccessBoundaryTest`, `OpsContractTest`, `OpsWorkingHoursTest`, `OpsBusTest`, `OpsCliTest`, `ArchitectureRulesTest`, `acceptance.spec.ts`). The CLI adds or re-enrols an operator alone only by the break-glass, refused once N+1 operators are active or hold a live invitation, a re-enrolment once N+1 operators other than its target are active, so an operator who lost every passkey in a quorum of N+1 is re-enrolled where no operator change could, and the renewal of an expired invitation also where an addition would be refused, checked under an advisory lock so concurrent runs cannot both pass, and the API role never uses it (`OperatorChangesTest`, `OpsCliTest`, `OpsBusTest`, `OpsApiTest`). The break-glass makes an active or invited operator an approver only while fewer than N+1 approvers are active or hold a live invitation and never past `idp.ops.max-approvers`, which counts every approver not removed and which `ops` refuses to start below N+1, holding the target's row before the advisory lock and recording `operator.break_glass_approver_granted` (`OperatorChangesTest`, `OpsCliTest`, `OpsApplicationTest`, `OpsApiTest`). Who is an approver changes otherwise only by an operator change: `GRANT_APPROVER` makes an active operator an approver only with the approvals of every other active approver but its author, and never fewer than N, counted again on each approval, so one approver who stays away blocks it, while `REVOKE_APPROVER`, and a re-enrolment or removal of an approver, need N alone. A grant is refused when it is submitted, again at its last approval and again when `worker` applies it, once `idp.ops.max-approvers` would be passed, counting every approver not removed and the grant that waits, or while the last grant an operator change applied, counted from the moment it took effect, is younger than `idp.ops.approver-grant-cooldown`, which the break-glass grant does not reset; one grant waits at a time, and each refusal answers 409 with `approver_cap_reached` or `approver_cooldown` and the earliest moment. A revocation keeps the operator's sessions and voids its approvals through `approver_since`; both are recorded as `operator.approver_granted` and `operator.approver_revoked` (`OperatorChangeTest`, `OperatorChangesTest`, `OpsApproverChangesTest`, `OpsContractTest`, `OpsApplicationTest`). Accepted risk: the CLI names its author by its AWS identity, so a person with that AWS access and an operator login can submit a tenant request through the CLI and approve it through the API under two names, and while fewer than N+1 operators can log in, add an operator by the break-glass. The guard protects against mistakes, not against IAM holders: AWS access already reaches the database credentials of `ops` and the environment of a CLI task, see [ADR-012](../adr/012-operator-requests-and-approvals.md) and [ADR-013](../adr/013-operator-accounts.md). No tenant is special to the platform: one left at the former `ops-sso` changes its plan by request, its SPs and its policy as any other (`TenancyServiceTest`, `FederationServiceTest`, `SessionsTest`). A message of `admin` that needs a feature of the plan is refused and audited without it, and every message of `admin` carries a feature or a reason to be free (`SecurityDecoratorTest`, `BusDenialTest`, `AdminEntitlementsApiTest`, `ArchitectureRulesTest`). Taking access away stays free, so a downgraded tenant still revokes users from an SP, removes an SP and takes the admin role from a co-admin, with a fresh login, while making an admin stays paid (`AdminEntitlementsApiTest`, `entitlements.test.ts`, `admin-plans.spec.ts`) |
| V8.2.2 | 1 | Done | T15, T32, T34, T36, T37 | Handlers take the user from the context and check ownership. The factor messages of the account name no user, and a passkey or a session of someone else reads as missing (`AccountApiTest`, `PasskeyServiceTest`, `SessionsTest`). An admin reaches only the users and SPs of the tenant whose schema holds the session, a user or an SP of another tenant reads as missing, an assignment that names a user of another tenant assigns nobody, a session of another tenant counts as none, and the journal holds only records of its own tenant (`AdminUsersApiTest`, `AdminServiceProvidersApiTest`, `AdminAuditApiTest`). A user signs in to an SP only while assigned to it (`admin-sp.spec.ts`). The operator reaches only `platform`, and `ops_runtime` reads no table or key of a tenant (`OpsAccessBoundaryTest`) |
| V8.2.3 | 2 | Done | T32, T34, T36 | [authorization.md](authorization.md) sets the fields of every role. `ops` reads only the domain of the contact of a request, never its ciphertext (`OpsAccessBoundaryTest`). A controller returns only types of its audience (`ArchitectureRulesTest`), the user card leaves out the IP and the details of audit records (`AdminUsersApiTest`), and the journal shows them to an admin, never those of an erased actor (`AdminAuditApiTest`) |
| V8.3.1 | 1 | Done | T30, T32, T34, T36, T37 | Authorization runs on the bus on the server (`BusDenialTest`, `OpsBusTest`), and the admin API refuses an ordinary user and an admin of another tenant there (`AdminUsersApiTest`, `AdminServiceProvidersApiTest`, `AdminAuditApiTest`). The console only hides the admin pages, and a user who calls the admin API from the browser still gets `403` (`admin-users.spec.ts`, `admin-sp.spec.ts`). It also only hides what the plan lacks, and the API refuses it on the bus whatever the console shows (`entitlements.test.ts`, `admin-plans.spec.ts`, `AdminEntitlementsApiTest`). The API of `ops` is closed without an operator session, and only login, enrolment and the name of the environment answer without one (`OpsApiTest`, `OpsLoginTest`) |
| V8.4.1 | 2 | Done | T31, T34, T36, T37 | Database roles isolate tenants (`TenantIsolationTest`), and the admin API reaches only the users, SPs and journal of its tenant (`AdminUsersApiTest`, `AdminServiceProvidersApiTest`, `AdminAuditApiTest`). In the browser two tenants share no flow, session or user (`login.spec.ts`), and the session of an admin of `acme` set at `globex` reaches none of its admin API (`admin-sp.spec.ts`) |

## V9 Self-contained Tokens

SAML assertions are the self-contained tokens. The IdP issues them and its SPs consume them.

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V9.1.1 | 1 | Done | T30 | Signatures are verified before content is used: of a request only the Issuer is read to find the key (`AuthnRequestValidatorTest`) |
| V9.1.2 | 1 | Done | T30 | Allowlist of signature algorithms, SHA-1 is refused. An SP setting names RSA-PSS or RSA with SHA-256 only, SHA-1 URIs are refused (`ServiceProviderTest`, `SignatureAlgorithmTest`) |
| V9.1.3 | 1 | Done | T30 | Keys come from pre-registered metadata, never from the message. SP certificates are stored from uploaded metadata (`FederationServiceTest`) |
| V9.2.1 | 1 | Done | T30 | Validity window is issued and verified. An assertion holds for five minutes from its issue (`ResponseBuilderTest`, `SamlInteropTest`) |
| V9.2.2 | 2 | N/A | | No component of the IdP accepts a self-contained token: it issues SAML assertions, and `ops` logs operators in with passkeys |
| V9.2.3 | 2 | Done | T30 | Audience is issued and verified. An assertion names the EntityID of its SP as the only audience and its ACS as the recipient (`ResponseBuilderTest`, `ResumeApiTest`) |
| V9.2.4 | 2 | Done | | Each assertion names one SP, EntityID is unique within a tenant (`FederationServiceTest`, `ResponseBuilderTest`) |

## V10 OAuth and OIDC

OAuth and OIDC are not part of the first version. This chapter must be revisited when they arrive.

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V10.1.1 | 2 | N/A | | No OAuth |
| V10.1.2 | 2 | N/A | | No OAuth |
| V10.2.1 | 2 | N/A | | No OAuth |
| V10.2.2 | 2 | N/A | | No OAuth |
| V10.3.1 | 2 | N/A | | No OAuth |
| V10.3.2 | 2 | N/A | | No OAuth |
| V10.3.3 | 2 | N/A | | No OAuth |
| V10.3.4 | 2 | N/A | | No OAuth |
| V10.4.1 | 1 | N/A | | No OAuth |
| V10.4.2 | 1 | N/A | | No OAuth |
| V10.4.3 | 1 | N/A | | No OAuth |
| V10.4.4 | 1 | N/A | | No OAuth |
| V10.4.5 | 1 | N/A | | No OAuth |
| V10.4.6 | 2 | N/A | | No OAuth |
| V10.4.7 | 2 | N/A | | No OAuth |
| V10.4.8 | 2 | N/A | | No OAuth |
| V10.4.9 | 2 | N/A | | No OAuth |
| V10.4.10 | 2 | N/A | | No OAuth |
| V10.4.11 | 2 | N/A | | No OAuth |
| V10.5.1 | 2 | N/A | | No OIDC |
| V10.5.2 | 2 | N/A | | No OIDC |
| V10.5.3 | 2 | N/A | | No OIDC |
| V10.5.4 | 2 | N/A | | No OIDC |
| V10.5.5 | 2 | N/A | | No OIDC |
| V10.6.1 | 2 | N/A | | No OIDC |
| V10.6.2 | 2 | N/A | | No OIDC |
| V10.7.1 | 2 | N/A | | No OAuth |
| V10.7.2 | 2 | N/A | | No OAuth |
| V10.7.3 | 2 | N/A | | No OAuth |

## V11 Cryptography

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V11.1.1 | 2 | Done | T26 | [crypto-inventory.md](crypto-inventory.md) holds the key policy and lifecycle after NIST SP 800-57, and the [runbook](key-compromise-runbook.md) covers a compromise. Rotation and moves of KEKs are tested (`KeyRotationJobsTest`, `KeyManagementServiceContract`) |
| V11.1.2 | 2 | Done | T26, T27 | The same document inventories keys, algorithms and certificates and where each may be used, SAML keys and certificates included |
| V11.2.1 | 2 | Done | T27 | Tink, the JDK, KMS, Bouncy Castle, WebAuthn4J and OpenSAML with Apache Santuario (`SignatureAlgorithmTest`) |
| V11.2.2 | 2 | Exception | T26 | Ciphertexts carry a key version in the Tink prefix, password hashes carry their parameters (`PasswordHasherTest`), and [crypto-inventory.md](crypto-inventory.md) describes replacing an algorithm. KEKs rotate in the KMS and move to another KMS without encrypting data again (`KeyRotationJobsTest`). See [Exceptions](#exceptions) for the tenant key |
| V11.2.3 | 2 | Done | T27 | AES-256, HMAC-SHA-256 and RSA-3072 SAML keys, a weaker or non-RSA signing key is refused (`SigningKeyTest`, `SigningKeyGeneratorTest`) |
| V11.3.1 | 1 | Done | T7 | Only AES-GCM through Tink and KMS envelopes (`FieldCipherTest`) |
| V11.3.2 | 1 | Done | T7 | Only AES-GCM (`FieldCipherTest`, `PlatformCipherTest`) |
| V11.3.3 | 2 | Done | T7 | Authenticated encryption with AAD bound to the row and field (`FieldCipherTest`) |
| V11.4.1 | 1 | Exception | | SHA-256 family everywhere except TOTP (`TotpCredential`), the SAML digest is fixed to SHA-256 (`ServiceProviderTest`, `ResponseBuilderTest`). See [Exceptions](#exceptions) |
| V11.4.2 | 2 | Done | T18 | Argon2id with `m=19 MiB, t=2, p=1`, an Appendix C value (`PasswordHasherTest`) |
| V11.4.3 | 2 | Done | | HMAC-SHA-256 and HKDF-SHA-256 (`BlindIndexTest`, `KeyHierarchyTest`), SHA-256 digests in every signature of a Response (`ResponseBuilderTest`) |
| V11.4.4 | 2 | N/A | | No key is derived from a password |
| V11.5.1 | 2 | Done | T24 | Key material, session tokens, TOTP secrets, recovery codes and every token in a mail use `SecureRandom`, with at least 128 bits and never a UUID, the enrolment token of an operator and the passkey challenges of `ops` with 256 (`InvitationTest`, `AccountRecoveryTest`, `SsoSessionTest`, `TotpCredentialTest`, `RecoveryCodeTest`, `OperatorsServiceTest`) |
| V11.6.1 | 2 | Exception | | RSA-PSS with SHA-256 by default, `rsa-sha256` only as an audited setting of one SP (`ServiceProviderTest`, `FederationServiceTest`, `SignatureAlgorithmTest`, `ResponseBuilderTest`). SimpleSAMLphp 2.5.3 verifies no RSA-PSS, so the local test SP is set to `rsa-sha256` (`SamlInteropTest`), passkeys accept only ES256, EdDSA and RS256 (`PasskeyServiceTest`). See [Exceptions](#exceptions) |

## V12 Secure Communication

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V12.1.1 | 1 | Done | T39, T40, T41 | SMTP accepts only TLS 1.2 and 1.3 (`WorkerApplicationTest`). So do RDS through `ssl_min_protocol_version` and PgBouncer on both sides (`modules/data`, `infra/pgbouncer`), and `app` towards Valkey (`ValkeyRateLimiter`). So does the edge: CloudFront towards viewers through `TLSv1.2_2021` and towards the ALB, and the public ALB through `ELBSecurityPolicy-TLS13-1-2-Res-2021-06` (`edge.tftest.hcl`), the internal ALB of `ops` through the same policy (`app.tftest.hcl`). Both ports of `app` and `ops` enable only TLS 1.3 and 1.2 towards the ALBs (`AppApplicationTest`), the collector takes nothing below 1.2 (`infra/otel-collector`, `ProductionTelemetryTest`), and AWS endpoints take nothing below 1.2 either. [communications.md](communications.md) lists every connection |
| V12.1.2 | 2 | Done | T40, T41 | CloudFront serves viewers with `TLSv1.2_2021`, the public ALB with `ELBSecurityPolicy-TLS13-1-2-Res-2021-06`: TLS 1.2 and 1.3, only ECDHE key exchange and AEAD ciphers (`edge.tftest.hcl`). The internal ALB of `ops` uses the same policy (`app.tftest.hcl`) |
| V12.1.3 | 2 | N/A | | No mTLS |
| V12.2.1 | 1 | Done | T40 | HTTPS only at the edge: pages redirect, the API and SAML refuse plain HTTP, CloudFront reaches the ALB by HTTPS alone, and the ALB has only an HTTPS listener (`edge.tftest.hcl`) |
| V12.2.2 | 1 | Done | T40 | Public certificates from ACM for `*.<domain>`, in `us-east-1` for CloudFront and in the region of the ALB, validated by DNS (`edge.tftest.hcl`) |
| V12.3.1 | 2 | Done | T39, T41 | SMTP requires STARTTLS. Every connection to Postgres is TLS: RDS refuses others with `rds.force_ssl`, PgBouncer with `client_tls_sslmode = require` (`ProductionDatabaseTest`). ElastiCache takes only TLS with `transit_encryption_mode = "required"` (`modules/valkey`), and the prod profile of `app` refuses a `VALKEY_URL` without it (`ThrottleApplicationTest`). The ALBs reach `app` and `ops` over HTTPS on both ports (`app.tftest.hcl`), the collector takes OTLP over HTTPS alone and writes to AWS over HTTPS (`ProductionTelemetryTest`, `telemetry.tftest.hcl`), and the deployed profiles refuse a server or an OTLP endpoint without TLS (`TlsGuardTest`, `OpsApplicationTest`, `WorkerApplicationTest`). [communications.md](communications.md) lists every connection |
| V12.3.2 | 2 | Done | T39, T41, T43 | SMTP verifies the server name (`WorkerApplicationTest`). Every client of Postgres uses `verify-full`: the services and `migrator` through the JDBC URLs of `modules/data`, PgBouncer towards RDS, the bootstrap tasks through libpq (`ProductionDatabaseTest`). `app` verifies the certificate and name of Valkey, which `verifyPeer` in the URL cannot turn off (`ValkeyTlsTest`). The exporters verify the certificate and name of the collector and refuse another host (`ProductionTelemetryTest`). CodeQL fails a pull request that adds a `TrustManager` accepting every certificate, a host name verifier accepting every name or SMTP over SSL without the name check, tests included (`codeql.yml`, `code-scanning.test.mjs`) |
| V12.3.3 | 2 | Staging | T41 | TLS from the ALBs to `app` and `ops`, health checks included, and from the services to the collector (`app.tftest.hcl`, `AppApplicationTest`, `OpsApplicationTest`, `ProductionTelemetryTest`). Only the health check of `worker` stays plain HTTP, on `localhost` inside its own task. Proving on staging that the targets of `app` and `ops` turn healthy over HTTPS with the certificates of the internal CA remains |
| V12.3.4 | 2 | Exception | T39, T41 | A client of Postgres trusts one CA alone: PgBouncer is certified by the internal CA of `modules/pki`, RDS by its root of `ca_cert_identifier`, and a certificate of another CA or for another name is refused (`ProductionDatabaseTest`). `app` trusts for Valkey only the roots of Amazon Trust Services in `VALKEY_TLS_CA`, never the JVM trust store, and refuses `rediss://` without them (`ValkeyTlsTest`, `modules/valkey`). The exporters trust only the internal CA in `OTLP_TLS_CA` and refuse a collector of another CA (`ProductionTelemetryTest`). `app` and `ops` serve certificates of the internal CA, which the ALBs do not verify, see [Exceptions](#exceptions) |

## V13 Configuration

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V13.1.1 | 2 | Done | T41 | [communications.md](communications.md) lists every connection, the external services and why no user sets the address of one, by inspection |
| V13.2.1 | 2 | Done | T39, T41 | Each service has its own database role (`DatabaseRolesTest`). In AWS each task, the CLI and the recovery run of `migrator` included, runs as a task role of its own that only ECS tasks of the account assume, apart from the execution role that reads its secrets (`iam.tftest.hcl`, `app.tftest.hcl`) |
| V13.2.2 | 2 | Done | T39, T41, T42 | Roles have per-table grants (`DatabaseRolesTest`, `OpsAccessBoundaryTest`). IAM grants each task role only the calls it makes, on the platform KEK, the aliases of tenant KEKs and the erasure journal by name, without wildcards in actions and without deletes in the journal, and a release of `migrator` gets none. The key policy that `worker` attaches to each tenant KEK grants `app` only `Decrypt` and `worker` what provisioning, moves and offboarding call. Every task role denies `ecs:ExecuteCommand`, `ops` and the CLI every call of Secrets Manager (`iam.tftest.hcl`). The role `deploy` of a release updates only `app`, `worker` and `ops`, runs only `migrator`, the CLI and `role-passwords` in the cluster of the environment, and passes only their roles and only to ECS tasks, never that of `recovery` (`release.tftest.hcl`). `Deploy` and `Rollback` run from `main` alone, and the GitHub environments that the OIDC trust names admit `main` alone, see `infra/terraform/README.md` |
| V13.2.3 | 2 | Done | T39 | Terraform generates every credential of the services into Secrets Manager: database passwords, the Valkey token and the HMAC key of Throttle as write-only values, the SMTP credentials of SES from an IAM key of their own (`modules/keys`, `modules/mail`), and RDS manages the master password itself. The origin header of CloudFront is written the same way and reaches the state only through CloudFront and the ALB, which keep it in their configuration. Default ones stay in the local environment, and the prod profile of `app` refuses its Valkey and HMAC key (`ThrottleApplicationTest`) |
| V13.2.4 | 2 | Done | T39, T41 | The private subnets have no route out of the VPC, and every egress rule of a security group names another group or the prefix list of the S3 endpoint, never an address range: AWS through the interface endpoints on 443, SES on 587 from `worker` alone, PgBouncer, Postgres for `migrator` and `worker`, Valkey for `app`, the collector on 4318 for `app`, `worker` and `ops`, the services from their load balancers (`network.tftest.hcl`, `app.tftest.hcl`, `telemetry.tftest.hcl`, `modules/data`, `modules/valkey`) |
| V13.2.5 | 2 | Done | T39, T41 | The same allowlist: a new destination is a new rule or a new interface endpoint in `interface_endpoints`, and there is no default egress (`network.tftest.hcl`, `app.tftest.hcl`) |
| V13.3.1 | 2 | Done | T39, T41 | Database passwords and the TLS key of PgBouncer live in Secrets Manager, and the images read them from the environment that ECS fills (`infra/pgbouncer`, `infra/db-bootstrap`). The bootstrap sets a password with `\password` of psql, which sends Postgres a SCRAM verifier, so no statement that Postgres logs or Performance Insights samples holds one (`ProductionDatabaseTest`). The secrets of the services are there too, listed by variable in the output `services` of `infra/terraform`. The task definitions take each of them through `secrets`, and the execution role of each task reads only its own (`app.tftest.hcl`) |
| V13.3.2 | 2 | Staging | T41 | One IAM role per task. The key policies deny by `aws:PrincipalArn`, for the root user too: `ops` and the CLI everything on a tenant KEK and everything but `Encrypt` on the platform KEK, `Decrypt` of a tenant KEK to all but `app`, `worker` and the recovery run, of the platform KEK to all but `worker`, `ScheduleKeyDeletion` of a tenant KEK to all but `worker` and the recovery run, `ReEncrypt*` and `CreateGrant` to everybody (`iam.tftest.hcl`). Only `worker` gets the tenant policy as `KMS_AWS_KEY_POLICY` (`app.tftest.hcl`). Left: proving on staging that AWS refuses `ops` the `Decrypt` of a tenant KEK and accepts `CreateKey` of `worker` with that policy |
| V13.4.1 | 1 | Done | T2 | `.dockerignore` admits only built jars |
| V13.4.2 | 2 | Done | T41 | JDWP exists only in local compose. `modules/app` refuses JDWP, `-Xdebug` and `-Xrunjdwp` in any variable of a service and checks the final environment of each task definition, which sets no JVM options (`app.tftest.hcl`) |
| V13.4.3 | 2 | Done | T40 | nginx runs with `autoindex off` and answers a directory under `assets/` with `404` (`render-nginx.test.mjs`, `make smoke`). In AWS the CloudFront Function, on the request of every behavior of S3, asks S3 only for an `index.html` or a key under `assets/`, never for the root of the bucket, on the same cases as nginx (`spa-rewrite.test.mjs`, `check-nginx.mjs` in `make smoke`, `edge.tftest.hcl`). The bucket is read only through CloudFront with origin access control, and its policy denies CloudFront every listing, so a missing key is a `403` that the distribution passes on uncached (`static.tftest.hcl`, `edge.tftest.hcl`) |
| V13.4.4 | 2 | Done | T23 | `TRACE` is refused (`ResponseHeadersTest`, `OpsApiTest`) |
| V13.4.5 | 2 | Done | T41 | Management port exposes only health (`AppApplicationTest`). In AWS only the security group of its ALB reaches 8081 of `app` and `ops`, for the health check, the target groups forward requests to 8080 alone, and `worker` takes no traffic (`app.tftest.hcl`) |

## V14 Data Protection

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V14.1.1 | 2 | Done | T25 | [data-protection.md](data-protection.md) classifies data, by inspection |
| V14.1.2 | 2 | Done | T25 | The same document sets encryption, integrity, retention, logging and access per class, by inspection |
| V14.2.1 | 1 | Done | T31 | Every mail token travels in the URL fragment and reaches the API in a request body (`TenantProvisioningProcessTest`, `RecoveryMailTest`, `RecoveryApiTest`), the enrolment link of an operator too, `https://ops.<domain>/enrol#token=…`, whose page drops the fragment before it calls the API (`OperatorEnrolmentMailHandlerTest`, `OpsLoginTest`, `address.test.ts`). The SAML Redirect binding carries only the AuthnRequest, and the way on to the login only opaque IDs, each worthless without the cookie of the browser (`SsoApiTest`). The login page takes the token from the fragment and drops the fragment from the address before it calls the API (`pages.test.ts`, `login.spec.ts`) |
| V14.2.2 | 2 | Done | T40 | The edge caches no response of `/api/*` and `/saml/*` and no error at all, so nothing of one tenant reaches another (`edge.tftest.hcl`). The application has no response cache |
| V14.2.3 | 2 | Done | T31 | The pages load nothing from another origin: the CSP allows only `'self'` (`render-nginx.test.mjs`), and a whole login requests nothing from elsewhere and runs only the scripts of its own bundle (`login.spec.ts`) |
| V14.2.4 | 2 | Done | T38 | Field encryption, audit, users, sessions, erasure and its reapplication after a restore are merged (`FieldCipherTest`, `AuditTest`, `IdentityServiceTest`, `SessionsTest`, `ErasureTest`, `ReapplyErasuresJobTest`), and logs hold no personal data (`NoPiiInLogsTest`). After a journey through invitations, factors, sessions, flows, SAML, mail tokens and audit, no column of any table and no key or value of Valkey holds a personal value, password, secret or token as given, in any case or in base64 or hex (`PlaintextAtRestTest`). Neither do the tables after a tenant request, a re-invite request and provisioning hold a contact (`OpsAccessBoundaryTest`, `TenantProvisioningProcessTest`), nor after a rejection or cancellation (`TenancyServiceTest`) |
| V14.3.1 | 1 | Done | T32, T33 | Logout answers with `Clear-Site-Data: "cache", "storage"` and clears the session and CSRF cookies, also without a live session (`AccountApiTest`). The console leaves the pages of the account, then drops the TanStack Query cache and resets every Pinia store, also when the server cannot be reached (`console.test.ts`, `account.spec.ts`) |
| V14.3.2 | 2 | Done | T23 | `Cache-Control: no-store` on all `/api/*` (`ResponseHeadersTest`, `OpsApiTest`) |
| V14.3.3 | 2 | Done | T31 | The login keeps nothing in IndexedDB or Cache Storage and only the keys below in local or session storage, and a script can read only the `__Host-csrf` cookie, the others are `HttpOnly`. `login.spec.ts` reads all of it midway through a login and after it, `account.spec.ts` after the console has shown recovery codes. The pages write two keys: `idp:reloaded-at` in session storage, the time of its last reload, and `idp:locale` in local storage, the language `en`, `ru` or `ja` a user picked in the language switcher of the login or the account menu of the console. Detecting the language from the browser writes nothing, so both specs expect local storage empty without a pick, as `languages.spec.ts` does for a browser that asks for Russian, and the logout's `Clear-Site-Data: "cache", "storage"` erases the pick, which `languages.spec.ts` proves after a pick in each language |

## V15 Secure Coding and Architecture

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V15.1.1 | 1 | Done | T42 | `docs/security/dependencies.md` sets remediation time frames by severity and update time frames, and `Deploy` stops on a breach (`vulnerabilities.test.mjs`) |
| V15.1.2 | 2 | Done | T42 | Every release keeps CycloneDX SBOMs of the jars, the apps and every image it runs with their OS packages as an artifact, and `registries.mjs` allows only Maven Central, the Plugin Portal, Shibboleth for OpenSAML and npm, in CI and the release (`registries.test.mjs`) |
| V15.1.3 | 2 | Done | T23 | `docs/security/limits.md` lists expensive operations |
| V15.2.1 | 1 | Done | T42 | Trivy over the SBOMs of a release, the OS packages of the images it runs included, and the age of open Renovate pull requests stop `Deploy` past the time frames of `docs/security/dependencies.md` before any revision names a new image (`vulnerabilities.test.mjs`, `images.test.mjs`) |
| V15.2.2 | 2 | Done | | Throttling, the hash semaphore and the limits on flows, open SAML requests and request size are merged (`HashLimitTest`, `LoginLimitsTest`, `SamlRequestsTest`). An inflated request is cut at 32 KiB before parsing (`AuthnRequestValidatorTest`) |
| V15.2.3 | 2 | Done | T41 | Seed and the local approver run only in `local` (`LocalSeedTest`, `LocalApproverTest`). `modules/app` gives every task `prod` or `staging` and refuses `local` and a profile from the settings of the root (`app.tftest.hcl`), and `ops` refuses `local` beside either (`OpsApiTest`) |
| V15.3.1 | 1 | Done | T32, T34, T36 | Audiences own their responses and build them field by field (`ArchitectureRulesTest`), and every contract test checks that a response carries exactly the fields of its schema (`FlowContractTest`, `AccountContractTest`, `AdminContractTest`, `OpsContractTest`) |
| V15.3.2 | 2 | Done | T6 | The OpenBao client keeps the JDK default of not following redirects, by inspection |
| V15.3.3 | 2 | Done | T23 | Requests list their fields, unknown fields are refused (`FlowApiTest`, `OpsApiTest`) |
| V15.3.4 | 2 | Staging | T40 | One trusted header, `CloudFront-Viewer-Address` as `address:port` with IPv4 or IPv6, and the address of the socket when it is missing or malformed, never `X-Forwarded-For` (`ClientIpTest`, `ThrottleApplicationTest`). CloudFront sets it for `/api/*` and `/saml/*`, the WAF counts the same viewer address, and Terraform hands `app` the header as `CLIENT_IP_HEADER` (`edge.tftest.hcl`). Proving on staging that CloudFront overwrites a value sent by the client remains |
| V15.3.5 | 2 | Done | T31 | Kotlin is statically typed. The frontend is strict TypeScript with `noUncheckedIndexedAccess`, checked by `make lint-frontend` in CI, and lint enforces `eqeqeq` (`lint.test.ts`) |
| V15.3.6 | 2 | Done | T31 | Lint forbids index signatures and `Record`, so data with keys from outside goes in `Map` and `Set` (`lint.test.ts`) |
| V15.3.7 | 2 | Done | | Each value of the API has one declared source (`FlowApiTest`). A repeated SAML parameter, an encoded copy of its name, or one in the URL of a POST is refused (`AuthnRequestValidatorTest`, `SsoApiTest`) |

## V16 Security Logging and Error Handling

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V16.1.1 | 2 | Done | T38 | [logging.md](logging.md) lists the lines of every layer, their format, destinations, retention and access, by inspection |
| V16.2.1 | 2 | Done | T38 | Audit records actor, action, target, IP and time (`AuditTest`), a log line names the service, the tenant, the correlation and the span (`LogsTest`) |
| V16.2.2 | 2 | Done | T38 | Audit stores instants, log lines carry `@timestamp` in UTC (`LogsTest`) |
| V16.2.3 | 2 | Done | T38 | The console and OTLP to the collector, the latter only with an endpoint (`AppApplicationTest`), as [logging.md](logging.md) lists |
| V16.2.4 | 2 | Done | T38 | ECS JSON on the console and OTLP records with the same fields (`LogsTest`) |
| V16.2.5 | 2 | Done | T38 | The bus logs no payloads (`BusDecoratorsTest`), failures drop exception texts (`FailuresTest`), request spans carry no email, password or SAML message (`TracingTest`), and neither do the lines of logins, refusals, failures and a SAML login (`NoPiiInLogsTest`) |
| V16.3.1 | 2 | Done | T23 | Successful and failed logins with the factor type (`FlowApiTest`). In `ops` a login is `operator.logged_in` with the passkey, a refused login `operator.login_refused` and a refused enrolment `operator.enrolment_refused`, each with its reason (`OperatorsServiceTest`, `OpsLoginTest`). Whatever WebAuthn4J throws on a passkey response is a failed login, never an error: an exception outside its own types also logs `event=passkey.response_rejected` with its class (`PasskeyServiceTest`, `FlowApiTest`) |
| V16.3.2 | 2 | Done | | Bus denials are audited, a refusal for the plan as `access.feature_required` (`BusDenialTest`). A refused AuthnRequest reaches the log of security events and not the journal, since an anonymous caller sends it (`SsoApiTest`). A user refused for lack of an assignment is audited as `sp.login_denied` (`SignInTest`, `ResumeApiTest`) |
| V16.3.3 | 2 | Staging | T38, T41 | Denials are audited, and a throttle refusal and a refused SAML message reach the log of security events with the reason and the tenant, never the content (`ThrottleTest`, `LoginLimitsTest`, `SamlThrottleFilterTest`, `SsoApiTest`). Failed logins are counted (`FailureMetricsTest`), and both have alerts in `dev-tools/lgtm/alerts.yaml` and CloudWatch alarms in AWS, as have blocks of the WAF and, through CloudTrail, `Decrypt` outside the services, key policies and deletions, RDS snapshots leaving the account, the root user and IAM (`alarms.tftest.hcl`). The plan shows the filter patterns and the queries as text, so proving on staging with `aws logs test-metric-filter` and a sample of each event that every alarm fires remains |
| V16.3.4 | 2 | Staging | T38 | An unexpected failure and a TLS failure to a backend are logged without their text and counted in `idp.failures` with `tls` (`FailureMetricsTest`, `FailuresTest`, `OutboxDispatcherTest`), with alerts in `dev-tools/lgtm/alerts.yaml` and the same CloudWatch alarms in AWS (`alarms.tftest.hcl`). Proving on staging that the Metrics Insights queries of the alarms read the series the collector exports remains |
| V16.4.1 | 2 | Done | T38 | The JSON encoder escapes line breaks and control characters (`LogsTest`) |
| V16.4.2 | 2 | Staging | T41 | Audit is append-only (`AuditTest`), and only an admin of the tenant reads its journal (`AdminAuditApiTest`). Every log group has deletion protection, the task roles deny CloudWatch Logs, X-Ray and CloudWatch, the execution roles and the collector deny reading, shortening and deleting lines, and only the read policy of the on-call engineers reads them (`telemetry.tftest.hcl`, `iam.tftest.hcl`, `app.tftest.hcl`), as [logging.md](logging.md) says. CloudTrail keeps the actions in AWS a year with digests of its files, in a log group under deletion protection that its role only appends to and a bucket that refuses deletes, and an alarm fires when somebody changes the trail, a log group or its retention (`alarms.tftest.hcl`). Proving on staging that the alarm of `monitoring-changes` fires on a changed retention remains |
| V16.4.3 | 2 | Done | T41 | Logs leave the services over OTLP for the collector (`LogsTest`), which writes them to CloudWatch Logs, apart from the services, with the lines of `idp.security` in a group of their own (`ProductionTelemetryTest`). The console goes there through ECS |
| V16.5.1 | 2 | Done | T23 | `BusExceptionAdvice` answers refusals without a body, an unexpected error answers in general terms (`FailureResponsesTest`) |
| V16.5.2 | 2 | Done | T23 | Valkey, KMS and database failures are handled (`ThrottleTest`, `KeyHierarchyTest`, `FailureResponsesTest`) |
| V16.5.3 | 2 | Done | T23 | The bus denies on a missing rule (`BusDecoratorsTest`), a failed step proves nothing and opens no session (`FailureResponsesTest`) |

## V17 WebRTC

The application has no WebRTC.

| ID | L | Status | Tasks | Control |
|---|---|---|---|---|
| V17.1.1 | 2 | N/A | | No TURN service |
| V17.2.1 | 2 | N/A | | No media server |
| V17.2.2 | 2 | N/A | | No media server |
| V17.2.3 | 2 | N/A | | No media server |
| V17.2.4 | 2 | N/A | | No media server |
| V17.3.1 | 2 | N/A | | No signaling server |
| V17.3.2 | 2 | N/A | | No signaling server |
