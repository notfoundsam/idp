# ADR-025: The overview of an admin

## Status

Accepted

## Decision

- **The first page depends on the role:** `/console/` shows an admin the overview of the organisation and everybody else their sign-in methods, which have the path `/console/security` for both.
- **What it holds:** what needs an admin, with the page that settles it. How many active users, groups and services there are. The last five changes of the organisation, by name. A new organisation also gets its first steps, as far as its plan has them.
- **What needs an admin:** a service that fails to take accounts, a directory token that ends within 14 days or has ended, a user limit taken by 90% or more, a rotation of the signing keys left open, a single active admin, and invitations not accepted.
- **Changes without the routine:** sign-ins, sent invitations and the accounts `worker` keeps in services stay in the audit log. `NOTABLE` in `GetOverview` lists what counts.
- **One query:** `GET /api/admin/overview` reads all of it in one transaction and stores nothing. It takes the limit of the lists of users. It names at most the people of five records, so it leaves no `users.listed`.

## Rationale

An admin who signs in comes for the organisation, and the form that changes their own password told them nothing about it. Each problem had a page of its own, so a token that ran out or a service that stopped taking accounts was seen only by who went to look, or in a mail sent once.

Counting on each visit costs a few index reads on tables the size of one tenant. A stored summary would need every context to announce its changes, and could be wrong.
