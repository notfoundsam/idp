# ADR-018: Groups of users and the directory of a customer

## Status

Accepted.

## Decision

- **Groups give access:** `identity` owns groups and their members, `federation` the services a group opens. A user gets into a Service Provider when assigned directly or through a group, asked at every login. A Service Provider lists its direct users and its groups, never everybody a group brings.
- **Giving is paid, taking is free:** creating a group, adding members and letting a group in need the feature `GROUPS`. Reading and everything that takes access away stay free on every plan, and a group keeps giving access after a downgrade.
- **Invited into groups:** an invitation can name groups, and the user is in them from the start. All or nobody: a group that is gone or belongs to the directory invites nobody. It needs `GROUPS` beside `CONSOLE_USERS`.
- **No service open to everybody:** a service has no switch that lets in the whole tenant. A group of everybody does that.
- **A product takes away what it gave:** the `DELETE` of the product API ends the direct assignment alone. A group the admin let in still brings the user.
- **SCIM 2.0 for the directory:** the audience `scim` of `app` serves RFC 7643 and 7644 at `/api/scim/v2` on the domain of the tenant, as far as Entra ID and Okta use it. Attributes the IdP does not keep are ignored, a password above all. The feature `DIRECTORY_IMPORT` is asked in the filter before the bus.
- **Bearer tokens:** an admin creates at most 5 tokens of 256 random bits, each for at most a year. The value is shown once and stored as SHA-256. Every admin gets a mail 14 days before one ends. A revoked token keeps its row, so the journal can name it.
- **Who decides about a managed user:** the directory gives the name and the login, an email or a username ([ADR-026](026-users-without-an-email.md)), and says whether the user is still there. It invites with the role `USER` and changes no role. It does not change a login of an admin and does not block the last one.
- **One login is the name in the directory:** `users.directory_login` holds which of the two logins the directory gave last, and `userName` reads back as that one. The directory finds a user it manages by that login alone, and one nobody manages yet by either.
- **Two blocks, told apart:** `users.directory_state` holds what the directory said last, `blocked_by_directory` whose block it is. The directory undoes only its own. An admin cannot unblock a user the directory deactivated, but can take the block over.
- **A deletion never erases:** a user the directory deletes is blocked, reads as gone over SCIM and comes back by being created again. Only an admin erases.
- **A managed group belongs to the directory** with its name and members, and an admin decides which services it opens. The directory never takes over a group an admin made, also not by its name.
- **Leaving a directory:** an admin disconnects it on every plan. Every token ends, users and groups are free to change, and whoever was blocked stays blocked until an admin says otherwise.
- **A CSV file for a customer without a directory:** an admin uploads it, sees what it would do and starts it. `worker` does the work in batches of 100 rows every 10 seconds, and the API only registers it. One import of a tenant is open at a time.
- **An import only adds:** it creates users with the role `USER`, gives names, creates groups and adds members. It blocks and erases nobody, changes no role, takes nobody out of a group, and leaves alone what a directory manages. The same file again changes nothing.

## Rationale

A directory reports people who left within the hour, where a list kept twice reports them when somebody remembers. That works only when nobody inside the IdP can quietly undo it, so an admin cannot let a leaver back in. The reverse holds as well: an admin who blocks a stolen account must not lose that block to the next sync, which repeats `active: true` for everybody.

Entra ID and Okta authenticate to a customer-made app with a token typed into a form, so the signed tokens of our products are no choice here. A token that lies in another system for a year has to be weaker than an admin. With the right to change the address of an admin it would open their account through a password reset, so it has no such right. An expired token stops leavers from being blocked without anybody noticing, and that is why the mail exists.

Two people of a directory can share what the IdP keeps as the two logins of one user, such as a number given out again. If the directory found a user by the login it never gave, the second person would be joined to the account of the first.

A group made by hand may open services that its members were chosen for one by one. If a directory could claim it by using its name, whoever fills that group in the directory would hand those services out without the admin of the IdP seeing it.

A switch that opens a service to everybody would keep nobody's access on record, so turning it off would lock out the whole company at once, from a time clock for example. Membership of a group stays with each person, ends one by one, and the invitation, the file and the directory all fill it.

The refusal for the plan stays out of the journal, because a directory goes on after a downgrade and repeats itself for each user of each sync.

A file is read by a person who may have picked the wrong one, so nothing happens before they saw the counts, the groups to be created and the rows left out. It says who should be there and nothing about who should not: a list exported last week, or half of one, must not lock out everybody it does not name. Unknown columns are refused, because whoever sends a column `role` expects it to do something.

Ten thousand invitations at once would exceed the rate of the mail service and hold a transaction for minutes. Batches with a pause take about 17 minutes for the largest file, a crash repeats at most one of them, and an admin can stop it in between.
