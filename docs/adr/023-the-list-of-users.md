# ADR-023: The list of users

## Status

Accepted

## Decision

- **An admin sees everybody:** the console lists the users of the tenant with email or username, name, role and status, the newest first, in pages of 50 that say which part of how many they show. The URL names the page. The members of a group and the users of a service show the same logins and the name, 100 at a time.
- **What narrows it:** role, status, a group, and a service, which means everybody who gets in, also through a group. The filters travel in the URL as IDs and states, never as a login or a name.
- **No search by a part and no order by name:** only the whole email or username finds a user, through the blind index ([data-protection.md](../security/data-protection.md)).
- **Access from the side of the user:** an admin selects users in the list and gives all of them a service or a group, or does so on the card of one. The page of the service and of the group do the same from their side. What comes through a group is taken away in that group, and the members of a group that the directory manages change only there ([ADR-018](018-groups-and-directories.md)).
- **What guards it:** each list takes 600 requests an hour for each admin, and `users.listed` in the journal of the tenant says that an admin read one, at most once an hour for each. The audit log names users by their login, so both hold for it too.
- **Free on every plan:** it reads only, as the card of a user does, and needs no fresh login.

## Rationale

Until December 2026 no page showed the organisation: an admin had to know the whole address of a person, and groups and services named their users by ID. That kept a stolen session from learning who works for a tenant, but it stood in the way of every day: nobody could see who is an admin, who never accepted an invitation, or whom a service lets in.

An admin may open the card of any user, so the list gives no right they did not have. What it changes is the effort of copying all of it. The limit makes that slow for a large organisation, and the record lets the tenant see afterwards who did it. A record for each page would bury the rest of the journal.

Addresses and names are encrypted under a key of each user, so the database cannot compare them. A list sorted by name would have to open every user of the tenant for each page, and an index of parts of addresses would undo the encryption for whoever reads the database.

Pages go by an offset, not by a cursor as in the audit log. An admin has to see how long the list is and to come back to a place in it, and a user added meanwhile only moves the list by one. The audit log grows with every sign-in and is read by time, so there a cursor and "show older" fit better.
