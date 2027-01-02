# Sessions

A session starts when a login flow completes. It belongs to one user of one tenant and lives in that tenant's schema, so a token from another tenant finds nothing.

## Timeouts

Both timeouts come from the tenant policy and are read on every request, so tightening them reaches sessions that are already open.

| Timeout | Default | Ends the session |
|---|---|---|
| Idle | 30 minutes | After this long without a request |
| Absolute | 12 hours | This long after the login, whatever the activity |

[NIST SP 800-63B-4](https://pages.nist.gov/800-63-4/sp800-63b.html) sets the reference points. AAL2 asks for an overall timeout of no more than 24 hours and an inactivity timeout of no more than 1 hour. AAL3 requires an overall timeout of no more than 12 hours and asks for an inactivity timeout of no more than 15 minutes.

The default login is multi-factor, so AAL2 is the bar. Both defaults stay within it. The absolute timeout also meets AAL3 and covers a working day, so people log in about once a day. The idle timeout is half the AAL2 limit, because a workforce IdP is often left open on a shared desk. It is deliberately above the 15 minutes of AAL3, which would interrupt anyone reading a long page in an SP.

A tenant admin may change both, but only within AAL2: the idle timeout from 5 minutes to 1 hour, and the absolute timeout from the idle one to 24 hours. Longer values would take the tenant outside the Level 2 claim, so the policy refuses them. The idle timeout cannot go below 5 minutes, because the last seen time moves once a minute and a shorter one would end sessions in use, the admin's own too. A change needs a login at most 10 minutes old and the feature `CUSTOM_POLICY` of the plan, and is audited with the new values. A reset to the defaults is open on every plan. A policy saved under a former plan keeps applying after a downgrade until an admin resets it.

After the absolute timeout the user logs in with all required factors. After the idle timeout the same happens: no shortcut with a single factor exists.

The last seen time is written at most once a minute, so a busy session does not write on every request. The idle timeout can therefore end up to a minute early, and never late.

A flow that continues a session keeps its login time. Otherwise repeating flows would push the absolute timeout away for as long as the session stays in use.

## Tokens

A token is 256 bits from `SecureRandom`. Only its SHA-256 is stored, so a stolen database opens no session.

The token travels only in the `__Host-session` cookie, marked `Secure`, `HttpOnly` and `SameSite=Lax`. The prefix keeps the cookie on its exact host, so one tenant cannot set it for a neighbour. The cookie has no `Max-Age`: the server decides when a session ends.

A completed login issues a new token and a new session ID, and the previous token of that browser stops working. That covers a fresh login and a step-up that proves a new factor. A flow that proves nothing new leaves the session as it is, so two SPs opening in parallel tabs do not invalidate each other.

## Trusted devices

A login that proves MFA or a passkey marks its browser as a device of that user in this tenant ([ADR-015](../adr/015-trusted-devices-and-login-budgets.md)). The browser gets the `__Host-device` cookie, marked `Secure`, `HttpOnly` and `SameSite=Strict`, with a `Max-Age` of 90 days. Its value is 256 bits from `SecureRandom`, and only its SHA-256 is stored in `trusted_devices`, one row per user of that browser. A password alone never gives trust, nor does a TOTP or passkey enrolled in the same login, which only a password stood behind, nor a flow that continues a session without proving anything new. Such an enrollment still completes the login with its assurance, and the next login with that factor gives trust.

Every such login renews the trust for another 90 days and sends the same token again. A token the tenant does not know is never adopted, so a browser cannot pick its own. A user keeps at most 20 devices, and a login beyond that drops the one that logged in longest ago. `login.succeeded` records `device` as `new`, `renewed` or `none`, and `evicted` when a device went.

Trust ends with the sessions: a password reset, a block, an MFA reset, an admin ending the sessions of a user or of the tenant, an admin re-invite, a user ending all their other sessions in the account, and a suspension also delete the devices, and `session.revoked_for_user` and `session.revoked_for_tenant` count them in `devices`. A user who ends one other session ends the trust they gave the browser of that session, and `session.revoked` counts it in `devices`, so a session they do not recognise leaves no known browser behind. Removing a TOTP or a passkey, or changing the password, deletes the devices of the user without ending sessions, recorded as `device.revoked`. The browser of a session that is kept, the current one when a user ends their other sessions or changes a factor, keeps its trust. Logging out keeps it too, and an hourly cleanup deletes expired rows.

## The offer of a passkey

After a login with a code, or with a passkey of another device, the page offers a passkey for this device, where the device can keep one. A browser is offered one twice, 30 days apart, and then no more. `__Host-passkey-offers` holds the count and the time of the last offer and names nobody. It is `Secure`, `HttpOnly` and `SameSite=Strict`, with a `Max-Age` of 400 days that each such login renews. The storage of the page would not do, because a logout clears it. Where the tenant requires a passkey there is no offer: the login itself has the user register one.

## Forged requests

A request that changes something in a live session must carry the CSRF token in `X-CSRF-Token`. The token is an HMAC of a fixed word, keyed by the session token. It therefore needs no storage and no key of its own, survives a restart of `app`, and ends with the session. It reveals nothing about the session, and nobody can compute it without the cookie.

The token reaches the page in the `__Host-csrf` cookie, which is `Secure` and `SameSite=Strict` and deliberately not `HttpOnly`, because the page has to read it. Comparing the header with the session rather than with the cookie means a planted cookie would prove nothing.

`SameSite` alone is not enough: tenants are subdomains of one site, so a request from a neighbouring tenant counts as same-site.

A browser without a live session needs no token, and a dead session cookie does not count as one, so it never stands between a user and the login. Such a browser has nothing a forged request could reach. A flow needs its id, which another site cannot read, and the `__Host-flow` cookie, which is `SameSite=Strict`.

## Dangerous actions

A message can demand a recent login, and `SecurityDecorator` then compares the login time of the session with the clock. Older than 10 minutes, the request gets `403` with `reauthentication_required`, and the refusal is audited. The client starts a flow with `reauthenticate`, which ignores the session and asks for every factor again. That issues a new session with a new login time. The console's link to that login leads back to the section of the refused change, where the user makes the change again: the console never repeats it alone. A page that finds its session ended comes back after the login in the same way.

A flow that continues a session does not count: it keeps the login time, so it cannot refresh it. A principal that did not log in here never counts as fresh.

## Concurrent sessions

A user holds at most 10 live sessions, roughly one per browser and device. A login beyond that revokes the session seen longest ago and notes this in the `session.opened` audit record. The new login always succeeds, so nobody can lock a user out by filling the limit.

## Logout

Logging out revokes the session on the server, so its token opens nothing even if a copy survives in the browser. The answer clears `__Host-session` and `__Host-csrf` with `Set-Cookie` and sends `Clear-Site-Data: "cache", "storage"`. `__Host-device` stays: logging out does not end the trust of the browser ([ADR-015](../adr/015-trusted-devices-and-login-budgets.md)). `__Host-passkey-offers` stays as well, see above, and so does `__Host-locale`, the language a user picked, which the pages write and read themselves ([ADR-011](../adr/011-design-system-and-i18n.md)). The header leaves out `"cookies"`, because browsers clear those for the whole registrable domain, and tenants share one, so a logout would empty the cookies of every other tenant in that browser. Logging out is public and answers the same without a live session, so a browser whose session is already gone still clears itself. A live session needs the CSRF token for it like for any other change.

## Sessions in the account

A user sees their live sessions with the time of the login, the last activity, and the IP and User-Agent of the login, opened with the user's key. The current one is marked, and no session of someone else is listed: an id of one reads as missing.

Ending one other session or all of them needs a login at most 10 minutes old, like a change of a factor, so a stolen session cannot end the one of its owner. Ending all of them also ends the logins in progress, like a password reset. The current session ends only by logging out.

After a passkey or an authenticator app is added or removed, or the recovery codes are renewed, the client offers to end the other sessions, in the section where the change was made. New codes void the ones before but end no session that was opened with one. The change already needed a fresh login, so the offer works at once. A password change needs the current password instead, so it takes `endOtherSessions` and ends them in the same transaction as the new password.

## Revocation

Revoking joins the caller's transaction: a block or a password reset that rolls back leaves the sessions alone, and one that commits ends them together with the change. A revoked row stays until the hourly cleanup removes it.

The role and the status of the user are read on every request. A lower role applies from the next request, and a blocked user gets no further even before the sessions are revoked.

A suspended tenant is refused by its status before any session is read. The suspension event then revokes all its sessions, so they do not return when the tenant resumes.

A flow that took over a session fails once that session is revoked or timed out, so a dead session cannot pass its factors on.

## The IdP session and SP sessions

The IdP session is the only session this application holds for a user. Each SP keeps its own, created from the SAML Response and governed by that SP.

- Activity in an SP does not reach the IdP, so it extends neither IdP timeout.
- A new SP login while the IdP session is live needs no login, unless the SP asks for a fresh one or more assurance than the session has. The SP assignment is checked for every Response.
- Ending the IdP session does not end SP sessions, because Single Logout is outside the first version. The user has to log out of each SP, and an SP session runs until the SP ends it.
- An SP sees an ended IdP session only at its next redirect to the IdP, which then asks for a login.
- Every assertion states `SessionNotOnOrAfter`: the absolute end of the IdP session under the policy at the time of the Response. An SP that honours it ends its own session no later than the IdP session would have ended. The idle end moves with activity, so it is not stated. Many SPs ignore the attribute, so it is a ceiling the SP may apply, not a control the IdP enforces.
- `AuthnInstant` is the time of the login that opened the IdP session, not of the Response, so an SP can tell how old the authentication is.

What this means for revoking access:

| Action of an admin | IdP session | SP sessions already open |
|---|---|---|
| Withdrawing an SP assignment | Unchanged | Run on. The next login to that SP is refused |
| Blocking a user, resetting their MFA or password, or ending their sessions | Revoked at once | Run on until the SP ends them or `SessionNotOnOrAfter` passes |
| Ending every session of the tenant | Revoked at once, the admin's own too | Run on, as above |
| Suspending a tenant | Revoked at once, every request refused | Run on, as above |

Removing access at the SP at once needs the SP's own tools until Single Logout or SCIM exists.

## The session of `ops`

An operator logs in to `ops` with a passkey of their own, kept in `platform.operator_passkeys`, and with nothing else: `ops` is no SP of any tenant. A login moves the HTTP session to a new ID, or starts a new session when another operator was logged in there, and issues a new CSRF token in the `__Host-csrf` cookie, which every unsafe call echoes in `X-CSRF-Token`. The session lives in memory under the `__Host-ops-session` cookie, `SameSite=Strict`, and ends after 30 idle minutes and 12 hours after the login, which `OpsSessions` keeps. A restart of `ops` ends every operator session, and more than one task needs the sticky sessions of the ALB.

Every request asks the operator's row (`OperatorPrincipalFilter`): the session ends unless the operator is `ACTIVE` and the session started after `operators.sessions_valid_after`. Re-enrolling or removing an operator moves that moment to now, so every session of the operator ends at once. A re-enrolment reads now only once it has deleted the passkeys, so a login that held one of them commits first and its session ends too, and enrolling a passkey moves the moment again, so no session from before the enrolment comes back with it. Removing one of their own passkeys moves it too and ends every other session, while the session that removed it moves to a new ID and counts from after that moment, unless another request dropped it meanwhile: it then stays dropped, since that drop may as well have been a logout. A request whose session ended gets 401 on the API, and the page shows the login. The start of a login or an enrolment and the logout go on without the session instead, so a logout answers 204 either way. Every write of a session, from a tenant request to an approval and the addition or removal of an own passkey, and the options of an addition ask the row again inside their own transaction and hold it until they commit, so none lands between a re-enrolment, a removal or a removed passkey and their commit, and none keeps a session or a passkey that a removed passkey was meant to end. A run of the CLI has no session and skips this.

Adding an own passkey needs a login at most 10 minutes old (`RequiresFreshAuthentication`). A second login in a live session, the step-up, refreshes the login time and keeps the absolute end.
