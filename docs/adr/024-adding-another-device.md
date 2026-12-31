# ADR-024: Adding another device

## Status

Accepted

## Decision

- **A signed-in device lets a new one in:** under "Sign-in methods" of the account a user gets a one-time code, after a login at most 10 minutes old, as for any new factor. The new device takes it at `/add-device` and registers a passkey of its own.
- **Two forms of one code:** a QR code holds a link with a token of 256 random bits in the fragment, and 10 characters of Base32, 50 random bits, are typed next to the email or username. Only the SHA-256 of each is stored, in one row per user of `device_codes`.
- **What it opens:** one passkey and no session. The new device signs in with that passkey afterwards. The policy of the tenant is met either way, also where it requires a passkey.
- **What ends it:** 10 minutes, the passkey it registered, a newer code, a new password and an MFA reset. A passkey that was cancelled or refused spends nothing. A blocked user gets no further with one.
- **What guards it:** both steps on the new device have the limits of a login credential, and every refusal answers alike and is recorded without the login. The journal says that a code was issued and that a passkey came with one, and a mail tells a user who has an email of the passkey.
- **No approval from the old device:** the new device never asks the old one to confirm a login.

## Rationale

A passkey may live on one computer only, and a user who is not next to it could sign in elsewhere only with a recovery code, or, where the tenant requires passkeys, only after an admin reset their factors. The device where they are signed in can already add a passkey to itself, so a code that lets it do the same for another device gives no right it did not have.

The numbers follow NIST SP 800-63B-4 on binding an external authenticator: a code lives for 10 minutes at most, has 40 bits where the user also enters an identifier and 112 where they do not, and never travels by mail. Asking the user to sign in with the new passkey at once proves that it works.

A prompt "is it you?" on the old device trains people to confirm logins that somebody else started. With a code the user carries the secret from the old device to the new one, so nobody else can start it. A user can still be talked into reading the code out, which the page warns of and the mail reveals.
