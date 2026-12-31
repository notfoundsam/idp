# ADR-026: Users without an email

## Status

Accepted

## Decision

- **An email, a username or both:** a user signs in with either, and so asks for a new password and adds a device. Both are encrypted and found through a blind index, the username under a prefix that no address can have. A login with `@` is looked up as an email, any other as a username. Where somebody has to be named, the email goes first.
- **An admin always has an email.** The domain and the database both refuse an admin without one.
- **A username** has 1 to 64 letters of ASCII, digits, `.`, `_` and `-` and starts with a letter or a digit. It is unique in the tenant whatever its case, full-width characters count as the plain ones, and leading zeros count. An admin gives, changes and removes it, but never the only login of a user, nor for a user the directory manages. Only the user adds an email, which counts once its mailbox confirmed it.
- **A link from the admin in place of the two mails:** for a user without an email an admin issues a one-time link, of 72 hours to accept the invitation or of 24 hours to set a new password. Its token is the one a mail would carry, 256 random bits in the fragment, stored as SHA-256, and a new one voids the one before. A reset opens no session and leaves the second factors alone. A block, a password the user sets and an email the user confirms end a reset link.
- **The console draws the link as a QR code** and shows it once, with a button that copies it. For many users at once it prints sheets, at most 100 a time, one for each person and three to a page, to be cut apart. The fragment also names the username, for the password manager of the phone.
- **Only for a user without an email.** Everybody else gets the mail, and no admin sees their link.
- **What guards a link:** a login of the admin at most 10 minutes old, limits of 60 and 30 calls an hour for each admin, and a record in the journal with the admin as the actor. Both links are free on every plan.
- **A service that needs an email refuses:** a Service Provider with the email as NameID gets no Response for a user without one, over SCIM no account is sent for them, and the directory of a customer does not see them. An address is never made up. The page of the refusal says that an email is missing and leads the user to add one, and the console marks the services that refuse somebody.
- **Accepted risk of the admin:** an admin who keeps a link can take the account of a user without an email over. An activation link opens it to whoever uses it first. A reset link does so at once when the user has no second factor, because the policy asks for none or the user never enrolled one, else after the admin reset the factors. Each of these steps needs a fresh login and stays in the journal under the name of the admin, and the user notices that the link or their password no longer works.
- **Accepted risk of the handover:** whoever opens an activation link first owns the account, so it is handed over in person.

## Rationale

People in a factory or a shop often have no mailbox at work, but a staff number that everybody knows. Without a login of their own they would share one, which is worse for the journal and for whoever leaves. An admin keeps an email, because the way back of an only admin and every warning to the admins go by mail.

Without `@` a username is never taken for an address, so one field takes both and one lookup answers it, in the same time for either. ASCII alone leaves no two usernames that look alike and are not the same. Case and width depend on the keyboard, and a Japanese one types full-width digits, so they do not tell two people apart.

A link that an admin sees can open the account to the admin. That is the price for somebody no mail reaches, and nobody else should pay it. The link for a new password lives longer than the hour of the mailed one, because a mail arrives in seconds and a person has to meet the other one, maybe on the next shift. The invitation already had the time for that. The phone in the hand of the user reads a QR code, so nobody types a long token by hand. Paper reaches a whole shift at once. A sheet speaks to one person and holds nothing of another, and three to a page save paper, while strips over its whole width need only straight cuts.

A made-up address would reach a service as a mailbox. The service would send its mails to nobody, or to whoever owns that domain, and might join the account with a stranger's. A refusal with its reason tells the admin to choose the persistent NameID or to have the user add an email.
