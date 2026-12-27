# ADR-018: Groups of users and the directory of a customer

## Status

Accepted.

## Decision

- **Groups give access:** `identity` owns groups and their members, `federation` the services a group opens. A user gets into a Service Provider when assigned directly or through a group, asked at every login. A Service Provider lists its direct users and its groups, never everybody a group brings.
- **Giving is paid, taking is free:** creating a group, adding members and letting a group in need the feature `GROUPS`. Reading and everything that takes access away stay free on every plan, and a group keeps giving access after a downgrade.
- **A product takes away what it gave:** the `DELETE` of the product API ends the direct assignment alone. A group the admin let in still brings the user.
- **SCIM 2.0 for the directory:** the audience `scim` of `app` serves RFC 7643 and 7644 at `/api/scim/v2` on the domain of the tenant, as far as Entra ID and Okta use it. Attributes the IdP does not keep are ignored, a password above all. The feature `DIRECTORY_IMPORT` is asked in the filter before the bus.
- **Bearer tokens:** an admin creates at most 5 tokens of 256 random bits, each for at most a year. The value is shown once and stored as SHA-256. Every admin gets a mail 14 days before one ends. A revoked token keeps its row, so the journal can name it.
- **Who decides about a managed user:** the directory gives the name and the address and says whether the user is still there. It invites with the role `USER` and changes no role. It does not change the address of an admin and does not block the last one.
- **Two blocks, told apart:** `users.directory_state` holds what the directory said last, `blocked_by_directory` whose block it is. The directory undoes only its own. An admin cannot unblock a user the directory deactivated, but can take the block over.
- **A deletion never erases:** a user the directory deletes is blocked, reads as gone over SCIM and comes back by being created again. Only an admin erases.
- **A managed group belongs to the directory** with its name and members, and an admin decides which services it opens. The directory never takes over a group an admin made, also not by its name.
- **Leaving a directory:** an admin disconnects it on every plan. Every token ends, users and groups are free to change, and whoever was blocked stays blocked until an admin says otherwise.

## Rationale

A directory reports people who left within the hour, where a list kept twice reports them when somebody remembers. That works only when nobody inside the IdP can quietly undo it, so an admin cannot let a leaver back in. The reverse holds as well: an admin who blocks a stolen account must not lose that block to the next sync, which repeats `active: true` for everybody.

Entra ID and Okta authenticate to a customer-made app with a token typed into a form, so the signed tokens of our products are no choice here. A token that lies in another system for a year has to be weaker than an admin. With the right to change the address of an admin it would open their account through a password reset, so it has no such right. An expired token stops leavers from being blocked without anybody noticing, and that is why the mail exists.

A group made by hand may open services that its members were chosen for one by one. If a directory could claim it by using its name, whoever fills that group in the directory would hand those services out without the admin of the IdP seeing it.

The refusal for the plan stays out of the journal, because a directory goes on after a downgrade and repeats itself for each user of each sync.
