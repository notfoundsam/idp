# Authentication

## Login steps

`AuthFlow` derives the next step from what was proved, the tenant policy, the factors of the user and the demands of the caller. A client cannot skip a step, because any other step is refused. A flow lives for a fixed time, and no step extends it.

The first step takes a login or a passkey. A login is an email or a username: with `@` it is looked up as an email, without as a username, in one lookup either way, so the time tells nothing. A login that matches nobody leads to the same password step as any other, and a user without a password gets it too, so the steps say nothing about an account. That step still takes a passkey, but only the passkey of the user who entered the login. A passkey fails the same way when the login belongs to someone else and when it belongs to nobody, so a valid passkey of one's own cannot probe logins.

MFA is required by default, and a tenant can relax it only for the `USER` role. The policy has no switch for `TENANT_ADMIN`, and the admin API refuses a body that names one. Relaxing needs a login at most 10 minutes old and the feature `CUSTOM_POLICY` of the plan, and is audited. A relaxed policy saved under a former plan keeps applying after a downgrade until an admin resets it to the defaults, which every plan may do and which requires MFA again. A passkey with user verification is enough on its own. A second factor the user enrolled is asked for even under a relaxed policy.

A user with no second factor enrolls one right after the password when MFA is required, so until then the password alone stands behind that enrollment. That login therefore never trusts its browser, see [sessions.md](sessions.md#trusted-devices). A user who already has a factor must pass it first, so a stolen password cannot add a new one. When a passkey is required, neither TOTP nor a recovery code replaces it.

A flow can start from a session and then asks only for what is missing. A demand for a fresh login makes the session count for nothing. The role, the factors and the policy are read again at every step, so a tighter policy or a new factor reaches a login in progress. See [sessions.md](sessions.md) for what a completed flow opens.

## Ways in

Every session starts from a completed `AuthFlow`, and no other code opens one. The operator CLI opens none at all.

| Way in | What it proves | Strength |
|---|---|---|
| Password and TOTP | Something known, something held | Multi-factor |
| Password and recovery code | Something known, a code saved once | Multi-factor, weaker in practice because a saved code can be copied |
| Passkey with user verification | A device and a local check | Multi-factor, phishing-resistant |
| Password alone | Something known | Single factor, only where a tenant relaxed MFA for the `USER` role |
| Password, then enrolling a factor | Something known, then a new factor | Multi-factor from then on. Until then the password alone stands behind the enrollment, so that login trusts no device |
| Invitation and a new password | Access to the mailbox, or for a user without an email the link an admin handed over, then a password of one's choice | Single factor. The flow goes on as after a password, so MFA follows unless a tenant relaxed it for the `USER` role |
| Code for a new device | A device signed in at most 10 minutes ago, then a code of 10 minutes that works once | Registers a passkey and opens no session, see [ADR-024](../adr/024-adding-another-device.md) |
| Password reset | Access to the mailbox, or for a user without an email the link an admin handed over | Replaces the password and opens no session. Other factors still apply |
| Operator passkey | A device and a local check, a discoverable passkey of `ops.<domain>` with user verification | Multi-factor, phishing-resistant. The only login of `ops`, see [sessions.md](sessions.md#the-session-of-ops) |
| Operator enrolment link | Access to the mailbox, a token of 256 bits valid 72 hours | Enrols the first passkey of an invited operator and opens no session |
| Operator CLI | IAM permission to start the one-off container | Outside the tenant boundary, sees no customer data, leaves `platform.operator_audit` |

## Login API

A flow lives in the URL and is bound to its browser by the `__Host-flow` cookie. Only the SHA-256 of the secret in that cookie is stored, as part of the key the flow is looked up by, so another browser finds no flow at all and reads the same as for an expired one. Tabs of one browser share the secret and keep separate flows.

A wrong credential, a running delay, an unknown login, a missing password, a blocked user and an invited user all give the same `422` with no body. An unknown login walks the same steps, costs the same database reads and one Argon2id hash, because `PasswordService.verify` hashes in every case. The status of the user is checked after the hash, so it does not show in the timing. Each refusal goes to the audit journal as `login.failed` with the factor, and with the user as the target when one is known. The entered login is not recorded, since people type passwords into that field.

A check reserves the flow first, with a lease in Postgres. A parallel request gets `409` before it spends an attempt or a one-time code, so a double click neither burns a code nor reports a wrong password. The lease ends by itself after 30 seconds if the check dies. It only decides who gives up: the version of the flow keeps the result correct without it.

Enrolling during a login is offered only at the step that asks for it, and proving a factor never allows adding one. Enrollment hands out recovery codes, because a user who enrolls during a login may have no other way back.

## Login through an SP

An AuthnRequest takes two steps. `/saml/sso` checks it and keeps it, then sends the browser on to `/saml/sso/{id}` by a page of its own. Only that second request reads the session and the `__Host-flow` cookie: a cross-site POST carries no `SameSite=Lax` cookie, a cross-site arrival carries no `Strict` one, and a navigation the page starts itself counts as same-site. A flow started without the secret of the browser would cut off its other tabs. The request is claimed once, by the first browser that comes back, and the flow returns to an opaque `/saml/resume/{id}`.

Nothing of a request counts before its signature holds. The Issuer finds the SP and its certificates, and an SP that signs must sign every request: by the query in the Redirect binding, enveloped over the root in the POST binding. SHA-1 is refused. The ACS is the default one, one named by its index, or one named by a URL registered to the character, and only HTTP-POST. A request that fails before the ACS is known leads to a page that says nothing of the request. Once the SP, its signature and the ACS are checked, an error goes to that ACS as a signed Response without an assertion.

The SP's demands become the demands of the flow, so a live session counts only where it meets them:

| Request | Flow |
|---|---|
| `ForceAuthn` | A fresh login, the session counts for nothing |
| `IsPassive` | No step at all. A flow that is not complete at once answers `NoPassive` |
| `RequestedAuthnContext` with `PasswordProtectedTransport`, `Password`, `unspecified` or REFEDS SFA | A single factor |
| `RequestedAuthnContext` with REFEDS MFA (`https://refeds.org/profile/mfa`) | Multi-factor |
| `RequestedAuthnContext` with `urn:idp:ac:classes:passkey` | A passkey. No standard class names a phishing-resistant login, so this one belongs to the product |

`exact` and `minimum` need the weakest listed class, `better` the next one above it, and `maximum` is met by any login. A request with only unknown classes or with declarations answers `NoAuthnContext`.

A request that names a Subject answers `RequestUnsupported`: the person at the keyboard decides who logs in. A `NameIDPolicy` may ask for the format set for the SP or for none, any other answers `InvalidNameIDPolicy`.

## The Response

The login page ends by sending the browser to `/saml/resume/{id}`, and everything is checked again there, because the browser may come back with another session than the one the flow left:

1. A live session, otherwise the page for a failed login. An anonymous visitor learns nothing about assignments, since they come later.
2. The request, taken for good, only with the `__Host-flow` secret of the browser that began it. A second visit and another browser get that page too.
3. The demands of the SP against this session: the factors reach the requested context, and after `ForceAuthn` the login is newer than the request.
4. The assignment. Without it the user is led to `/login/no-access` and the journal gets `sp.login_denied`. A user without an email gets the same at an SP that takes the email as NameID, with `reason=email_missing` in the journal and `reason=email` in the address of the page. A passive request answers `RequestDenied` at the ACS instead.

Both pages belong to the login app, so they speak the language of the user, and the endpoints answer `303`. Their addresses hold a random reference and nothing of the request. `/login/failed` never says which check failed: its reference is in the line `saml.request_rejected` or `saml.login_failed` of the log of security events, beside the reason. Once the session of the user is known, the journal gets `sp.login_failed` with the same reference and reason, so the admin of the tenant finds it too, and a login that nobody proved stays out of it. `/login/no-access` names the SP by its ID and the time, and its reference is on the record `sp.login_denied`. The admin searches the journal by the reference, which is random and opens nothing. The page reads the name of the SP and the login of the user from `/api/refused-logins/{id}`, which needs the session, and leaves out any part of the address that has another shape, so a link made by somebody else puts no words on it. `reason=email` in the address alone picks another text of the page itself, which offers to add an email. The way back is the host of the registered ACS.

The assertion is a bearer assertion for five minutes, with the SP as its only audience and the ACS as its recipient. It names the class the session proved, or the strongest requested class the session meets, the time of the login as `AuthnInstant`, and the absolute end of the IdP session as `SessionNotOnOrAfter`. The SP gets the attributes an admin released for it and nothing more, and only those fields of the user are decrypted. Each login reaches the journal as `sp.login`.

The persistent NameID is random, one per user and SP, and kept until either is deleted. Two SPs cannot join what they know of a user, a new email keeps it, and a new user under an old email gets another one. The email as NameID is a setting an admin chooses for one SP, which then lets in nobody without an email. The attribute `mail` is left out for them, and no address is made up.

## Recovery

A link that lets a user in or back in carries a token of 256 bits from `SecureRandom`. Only its SHA-256 is stored, it works once, and a new one replaces the old. An invitation lives for 72 hours, a password reset and an email change for one hour. The handler in `worker` issues the token, so it exists only in the mail, except for a user without an email, see below. It stands in the URL fragment, which browsers keep out of requests, logs and `Referer`, and the page sends it in a request body. The page drops the fragment as it opens, and a link pasted into a tab that already shows the page loads it anew, so the newer token takes the place of the one before. Any refused token goes to the audit journal as `recovery.token_refused` with its kind.

No mail reaches a user without an email, so an admin issues the link and hands it over, see [ADR-026](../adr/026-users-without-an-email.md). The token is that of an invitation, for 72 hours, or of a password reset, for 24 hours, because a person has to hand it over. `app` issues it, it stands only in the answer to the admin, which is `no-store`, and everything below holds for it as well. The console draws the link as a QR code to scan and can copy it. It shows both once, in a dialog that only its own button closes, unless the admin signs out or erases the user. It holds the page from the request until then, though at most 10 seconds for an answer that does not come, and keeps the token out of its cache, its address and the storage of the browser. An answer that comes after the admin left is shown to nobody, so the user needs a new link. The page that prints the QR codes of up to 100 users holds to the same rules. It keeps the codes until the admin says that the sheets are printed, because no browser tells, or leaves without them after a question. The fragment also names the username, so that the phone saves the password under it. Whoever makes a link writes that part, so the page shows it only in the shape of a username and sends it nowhere. Issuing one takes a login at most 10 minutes old and is audited as `user.invitation_issued` or `user.password_reset_issued` with the admin as the actor. A user with an email is refused, so no admin gets the link of anybody a mail reaches. A mail event of a user without an email issues no token, so it does not void the link that was handed out. An admin who keeps the link can take the account over, a risk that ADR-026 accepts: at once with an activation link or when the user has no second factor, else after resetting the factors.

An invitation is accepted on a flow, with the token and the first password in one call. The password is checked and hashed first, with no transaction open, and only then is the token spent, so a refused password keeps the invitation. A flow that took over a session does not take an invitation, so a browser with a live session starts one with `reauthenticate`.

Asking for a password reset answers the same in every case. A login that matches nobody costs the same index lookup, one event and one audit row, and the event finds no user and ends there. Only an active user with an email gets a mail, and it goes to the stored address, because the blind index folds spelling and another spelling of an address is not that mailbox.

A reset spends the token, stores the password and revokes every session in one transaction. It also ends the logins in progress, so a password proved before the reset cannot open a session after it, and it cancels a waiting email change, because the session that asked for it may be the stolen one. It opens no session and clears no factor, so the next login asks for everything the account has. A reset link that nobody used ends with a block, also for a user who is unblocked later, and with a password the user sets in the account, because someone else may hold it.

Changing the email needs a session whose full login is at most 10 minutes old. A flow that only continues a session does not count, so a client walks one with `reauthenticate`. The request stays sealed in `email_changes` until the new address confirms it, and an address that belongs to someone else is refused only there, so a request cannot probe who has an account. Confirming moves the address and its blind index and cancels a reset whose link went to the old address. The old address is kept in `email_change_notices` until the notice has gone out, for 7 days at most. Of two quick changes the first address gets the notice, because its owner is the one who may not have asked. A user without an email adds one in the same way under “Sign-in methods” of the console, with no old address to tell. The mails go there from then on, and a link for a new password that an admin handed over ends.

A user who lost every factor has no way back alone: no recovery route removes or adds a factor. `IdentityService.resetMfa` removes TOTP, recovery codes and passkeys, and the tenant admin calls it after confirming who asks. The admin's reset needs a login at most 10 minutes old and ends the user's sessions and logins in progress in the same transaction, so nothing proved with the old factors outlives them. An only admin who lost everything goes through the operator, see the [runbook](tenant-admin-recovery-runbook.md).

## Factors in the account

A signed-in user manages their own factors, and no message names a user: each handler takes the one of the session. Adding, removing or renewing a factor needs a session whose full login is at most 10 minutes old, as changing the email does, because a factor added by a stolen session would outlive it. Changing the password asks for the current one instead. A wrong current password counts as a guess at the password with the same delay, and a wrong current password, TOTP code or passkey answer is audited as `account.credential_refused`.

After any of these changes the user can end their other sessions at once, see [sessions.md](sessions.md#sessions-in-the-account). Every passkey and every authenticator app that is added, the first one during a login too, is told to its owner by mail, with a link to the page that removes it: whoever holds a stolen password may have added it. A password set by a reset link and factors that an admin reset are told by mail in the same way. No mail reaches a user without an email, who reads of all this at the next login instead, see [below](#notices-at-the-next-login). A confirmed TOTP is replaced by removing it first. Recovery codes come with a new factor only to a user who has none, so a second factor does not void codes saved for the first, and they go with the last second factor. A removal that would leave the user below the policy is refused with `422`: under MFA, which every policy asks of an admin, the last second factor stays, and under required passkeys the last passkey stays. Otherwise the account would stand behind the password alone, and the next login would let whoever holds it enroll their own factor. So a user replaces their only factor by adding the new one first, or the admin resets MFA. A passkey of someone else reads as missing.

## Notices at the next login

A user without an email gets no mail about their account, so `user_notices` keeps what changed: an added passkey, an added authenticator app, a password set by a reset link, factors an admin reset, and the first email. The notice is written in the transaction of the change, only for a user who has no email at that moment. An added email is told too, although mails go there from then on: whoever added it may not be the owner.

A completed login answers the notices of its user, and the page shows them before the browser goes on, also on the way to a service. A flow that only continues a session answers none. A change younger than 15 minutes when the login began waits for a later login (`idp.login.notice-hold`). Otherwise whoever just set a password would read of it at once, and whoever took the account over could confirm it in the same minute.

The user says that they know of the changes, which deletes the notices that were shown, by their IDs and only their own. That needs the session, its CSRF token and a login at most 10 minutes old, and is audited as `user.notices_confirmed` with the kinds. A user who does not know of them is told to change the password, to remove factors that are not theirs and to tell an admin, and on the way to a service that it may have to be opened again, because a SAML request waits for 15 minutes only. When an email was added, the advice begins with it: to have an admin remove it right away. A confirmation that fails or takes longer than 5 seconds does not hold the login up, and whatever was not confirmed comes again with the next one. A job deletes a notice after 90 days, and of each kind only the last five are kept, so many changes of one kind hide none of another.

The notices make a takeover visible, and prevent none. Whoever holds the account can confirm them once they are old enough, and then the owner reads nothing at the next login. What is left are the journal, which holds the change and the confirmation with their IP addresses, and the page “Sign-in methods”, which still lists an added factor. An admin who takes an account over by a reset link, see [ADR-026](../adr/026-users-without-an-email.md), leaves the owner with a password that no longer works, whether or not a notice is left.

An added email of somebody else outlasts a changed password. It is a login, the links for a new password and every later notice go there, and under a policy without a second factor such a link opens the account. The owner cannot undo it in the console, whose form only adds a first address. An admin removes it with a login at most 10 minutes old, and in the same transaction the password, every second factor, a waiting reset or change of the email, the sessions and the logins in progress go too. Nobody can sign in then until the admin hands over a reset link. The removed address gets a mail, and the journal `user.email_removed`. A service that got the address over SCIM keeps its account under it, which the console shows as the problem that the user has no email. The API refuses it for an account that began with its email (`users.email_added`): an admin who removed that one could issue a link and open an account whose links went to a mailbox alone.

The directory that manages a user decides on both logins. An email it adds leaves the same notice, and one it takes away ends the waiting links and gets the same mail. There the password, the factors and the sessions stay, because the person is the same and only lost a mailbox. A directory changes no login of an admin.

## Limits and lockout

An attacker who only wants to lock a user out can keep the delay of an account running by guessing once in every window. The delay stops at 15 minutes, so the owner can still log in between guesses, and it applies to passwords and TOTP but not to passkeys or recovery codes. No account is ever locked outright, because a lock would hand this attack a guaranteed result.

A device trusted for the user, see [ADR-015](../adr/015-trusted-devices-and-login-budgets.md), keeps a delay of its own for the password and for TOTP, in its row of `trusted_devices`. A login step from it counts there, and the counter of the credential is neither read nor claimed nor cleared, so the guesses of others at the account do not delay the owner's own browsers. The rule is the same: the attempt is claimed before the hash by a single `UPDATE` that loses to a parallel attempt, because parallel flows can share one stolen cookie, three failures are free, then one second doubling up to 15 minutes, and a success clears only that device's counter of that factor. A delayed device still computes the hash and gets the same `422` and `login.failed`, so neither the answer nor its time tells the delay apart. Every other browser, including a device trusted only for another user of the same browser, counts on the credential as before. `identity` keeps the check and the rule of the delay. `authentication` only stores the counter, behind the `AttemptCounter` port of `identity.application`.

The current-password check of `ChangePassword` and the TOTP checks in the account still count on the credential, so an attacker at the cap can delay those for a signed-in user. Against guesses from untrusted browsers only the limits by address and by tenant stand, see [ADR-003](../adr/003-password-hashing.md).

An attacker who wants to shut a whole tenant out can spend only the budget of unknown devices. For a small tenant two addresses do that, but it refuses only browsers no user logged in from before, with `new_device_limited`. The budget of known devices, 1,000 attempts a minute, is out of an attacker's reach without a trusted device, and each refused address spends nothing of either. A tenant that lets users log in with a password alone gives unknown devices the whole 1,000, because its users never become known, so there a hundred addresses are needed as before. [limits.md](limits.md) lists every limit.

## Context words

A password may not contain these words, compared in lowercase, as a whole and split at everything but letters and digits. Anything under three characters is ignored.

- the product name, which is `idp` until the product has a name of its own
- the subdomain and the name of the tenant
- the part of the email before `@`
- the username

## Passkeys

Passkeys follow WebAuthn through WebAuthn4J. They are discoverable, so a login starts before anyone is known and no response tells whether an account exists.

The relying party ID is the full host of the tenant, never the shared parent domain, and the origin is that host over HTTPS. A passkey of one tenant therefore fails on another twice: its credential is not in that tenant's schema, and its signature covers a different RP ID. Changing the host of a tenant breaks its passkeys.

Registration and login both require user verification. A passkey that passed it counts as multi-factor. Attestation is not requested, so no decision depends on the make of an authenticator.

Only ES256, EdDSA and RS256 are accepted. RS256 is a recorded exception to V11.6.1, because some platform authenticators offer nothing else. The application only verifies it and never creates such a signature.

Every challenge is 256 bits from `SecureRandom`, lives in Postgres for 5 minutes and works once. It is spent by a single `DELETE` before the response is verified, so a failed attempt also uses it up. A registration challenge belongs to its user and cannot finish a login, and the reverse. A login challenge belongs to the flow that asked for it, so a response signed for one flow is refused in another, even in the same browser.

A login challenge is created before anyone is known, so an anonymous caller can add rows. They expire and a job removes them, and the limit on unfinished flows bounds them meanwhile.

A signature counter must grow, except that an authenticator reporting zero keeps none. A counter that fails to grow means two copies of the key may exist: the login is refused and the denial goes to the audit log. The credential stays active, because the owner cannot be told from the copy. Synced passkeys usually report zero, so this catches copies only of hardware keys.

A login that ended with a code or with a passkey of another device, such as a phone that scanned the QR code of the browser, offers to add a passkey to this device, when the device can verify its user. The page completes the flow first, so the passkey is added by the new session through the account API, under its rule of a fresh login, and nothing is offered when only the second factor was proved on the page. The browser remembers the answer for 30 days, unless a logout clears its storage.

## TOTP

TOTP follows RFC 6238 with a 30-second step, six digits and HMAC-SHA-1. Authenticator apps implement this function, so it stays as a recorded exception to V11.4.1. Nothing else may use SHA-1.

The secret is 160 bits from `SecureRandom`, encrypted with the user's key and bound to the row and field. A new secret counts for nothing until a code from it is confirmed, and a confirmed secret cannot be replaced by a new enrollment.

The server accepts the current step and one step on either side. That is at most 30 seconds of clock drift in each direction, and it never accepts more than three codes at once. One step covers a phone that is slightly off and a code typed at the end of its step.

A step works once. The last used step is stored, and a conditional `UPDATE` refuses any step that is not newer, so a parallel request with the same code cannot pass. This also refuses an older code that is still inside the tolerance after a newer one was used.

Every attempt is counted before the code is checked, by a single `UPDATE` that loses when another attempt got there first. The delay is the same as for passwords: three free failures, then one second doubling up to 15 minutes. The counters survive a restart and do not depend on the throttle.

## Recovery codes

A user holds ten recovery codes. Each carries 128 bits from `SecureRandom`, and only its SHA-256 hash is stored. That entropy needs neither a salt nor a slow hash, because nothing can be guessed offline. New codes replace the old ones, so the console asks before it renews them, and shows them in a dialog that closes only once the user says that they are saved.

A code works once: using it deletes its row in a single statement, so of two parallel uses only one finds it. Using a code does not count attempts, because 128 bits cannot be guessed online and a running TOTP delay must not close the way back in.
