# ADR-026: Users without an email

## Status

Accepted

## Decision

- **An email, a username or both:** a user signs in with either, and so asks for a new password and adds a device. Both are encrypted and found through a blind index, the username under a prefix that no address can have. A login with `@` is looked up as an email, any other as a username. Where somebody has to be named, the email goes first.
- **An admin always has an email.** The domain and the database both refuse an admin without one.
- **A username** has 1 to 64 letters of ASCII, digits, `.`, `_` and `-` and starts with a letter or a digit. It is unique in the tenant whatever its case, full-width characters count as the plain ones, and leading zeros count. An admin gives, changes and removes it, but never the only login of a user, nor for a user the directory manages. Only the user or the directory that manages them adds an email. One the user adds counts once its mailbox confirmed it.
- **A file of users** names them by an email, a username or both. A row finds its user by either and gives a username to a user who has none. It is left out when its two logins are not those of one user, and when it brings an email for a user who has none.
- **The directory of a customer** names a user by `userName` alone, an email with `@` and a username without. Another value of the same kind replaces the login. A username in place of an email it gave takes the email away, and an email in place of a username is added to it. Links for a new password and a waiting invitation go with each change, the password, the factors and the sessions stay.
- **Our own products** name a user by an email or a username, one of the two in a call, and bring in people without an email on every plan. A product gets the subject and the status, never the link. Over SCIM it gets the username as `userName` and no `emails`. An account it has under the same username and another subject is not taken over.
- **A link from the admin in place of the two mails:** for a user without an email an admin issues a one-time link, of 72 hours to accept the invitation or of 24 hours to set a new password. Its token is the one a mail would carry, 256 random bits in the fragment, stored as SHA-256, and a new one voids the one before. A reset opens no session and leaves the second factors alone. A block, a password the user sets and an email the user confirms end a reset link.
- **The console draws the link as a QR code** and shows it once, with a button that copies it. For many users at once it prints sheets, at most 100 a time, one for each person and three to a page, to be cut apart. The fragment also names the username, for the password manager of the phone.
- **Only for a user without an email.** Everybody else gets the mail, and no admin sees their link.
- **What guards a link:** a login of the admin at most 10 minutes old, limits of 60 and 30 calls an hour for each admin, and a record in the journal with the admin as the actor. Both links are free on every plan.
- **A service that needs an email refuses:** a Service Provider with the email as NameID gets no Response for a user without one, and a service of the customer gets no account for them over SCIM. An address is never made up. The page of the refusal says that an email is missing and leads the user to add one, and the console marks the services that refuse somebody.
- **Notices at the next login:** no mail reaches a user without an email, so after a login, before the browser goes on, they read what changed in how they sign in: an added passkey or authenticator app, a password set by a link, factors that an admin reset, and an added email. The notice is written with the change. The page asks whether the user knows of it. Yes deletes the notices that were shown and is recorded in the journal, no says what to do. The login goes on whatever the user answers. Without a yes the notices come again, for 90 days at most.
- **A change waits 15 minutes** before a login shows it (`idp.login.notice-hold`). Of each kind the last five are kept.
- **Accepted risk of the admin:** an admin who keeps a link can take the account of a user without an email over. An activation link opens it to whoever uses it first. A reset link does so at once when the user has no second factor, because the policy asks for none or the user never enrolled one, else after the admin reset the factors. Each of these steps needs a fresh login and stays in the journal under the name of the admin, and the user notices that the link or their password no longer works.
- **What the notices do not prevent:** they stop no takeover, and whoever holds the account can confirm them away once they are 15 minutes old. The journal then holds that confirmation with its IP address, and an added passkey or authenticator app stays visible under “Sign-in methods”. So a login without a notice proves nothing.
- **An admin removes an added email,** because somebody else may have added it: whoever reads its mail can set a new password again and again, and the owner cannot undo that in the console. The password, every second factor, the waiting links and the sessions go with it, and the user comes back by a reset link of the admin. The address gets a mail about it. Only an account that began without an email loses one this way.
- **Accepted risk of the directory:** a token of the directory can give an account without an email a mailbox of its choice, and with it a link for a new password, as it can move the address of anybody but an admin. The user reads a notice, and the journal names the token. A directory that takes an email away lets an admin issue links for that user from then on, and the old mailbox gets a mail.
- **Accepted risk of the handover:** whoever opens an activation link first owns the account, so it is handed over in person.

## Rationale

People in a factory or a shop often have no mailbox at work, but a staff number that everybody knows. Without a login of their own they would share one, which is worse for the journal and for whoever leaves. An admin keeps an email, because the way back of an only admin and every warning to the admins go by mail.

Without `@` a username is never taken for an address, so one field takes both and one lookup answers it, in the same time for either. ASCII alone leaves no two usernames that look alike and are not the same. Case and width depend on the keyboard, and a Japanese one types full-width digits, so they do not tell two people apart.

An email in a file would hand an account to a mailbox without a word from its user, and one wrong line is enough for that. So a file adds an email only together with a new user.

A directory that stops sending a mailbox says that the person no longer has it, and it may belong to somebody else soon. An email left behind would go on opening the account. A username left behind opens nothing by itself, because no link is sent to it, so it stays when a mailbox comes.

A link that an admin sees can open the account to the admin. That is the price for somebody no mail reaches, and nobody else should pay it. The link for a new password lives longer than the hour of the mailed one, because a mail arrives in seconds and a person has to meet the other one, maybe on the next shift. The invitation already had the time for that. The phone in the hand of the user reads a QR code, so nobody types a long token by hand. Paper reaches a whole shift at once. A sheet speaks to one person and holds nothing of another, and three to a page save paper, while strips over its whole width need only straight cuts.

An admin who could remove any email could then issue a reset link and take over an account whose links went to a mailbox until then. An account that began without an email carried that risk from the start, so there the way back costs nobody a protection they had. Whoever added an address of their own held the account at that moment and may know the password or have enrolled a factor, so what is left of them goes at once and not step by step.

A product that could fetch the link would hold the key to an account whose other services it has nothing to do with, so the link stays with the admin. A username proves no person as a mailbox does. The same number may be somebody else in a product, and joining the two would show one person the data of the other, so a conflict that a person settles is the lesser harm.

A made-up address would reach a service as a mailbox. The service would send its mails to nobody, or to whoever owns that domain, and might join the account with a stranger's. A refusal with its reason tells the admin to choose the persistent NameID or to have the user add an email.

Whoever changed something signs in right after it, with the new password or the new passkey. Telling them what they did a minute ago teaches everybody to press yes without reading, and would let somebody who took the account over confirm the notice in that very login. So a change waits, and its owner reads of it at the first login that begins later. The price is an owner who signs in within those 15 minutes: they read of it one login later.
