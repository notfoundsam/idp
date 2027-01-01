# Connecting the directory of a customer

For the admin of a tenant whose organisation keeps its people in Microsoft Entra ID, Okta or another directory that speaks SCIM 2.0. It needs the plan Hub. The contract is `contracts/openapi/scim.yaml`, the decisions are in [ADR-018](adr/018-groups-and-directories.md).

## What it does

| In the directory | In the IdP |
|---|---|
| A user is assigned to the app | The user is created and gets a mail with an invitation, or without a mailbox waits for a QR code from you. One who is there already is taken over |
| Name, mailbox or username changes | The same here, see [Who has no mailbox](#who-has-no-mailbox). The old mailbox gets a notice |
| The user is disabled or no longer assigned | The user is blocked, and their sessions end |
| The user is active again | The block by the directory ends. One by an admin of the tenant stays |
| The user is deleted | The user is blocked and no longer managed. Only an admin erases |
| A group is assigned | The group with its members. An admin decides in the console which services it opens |

Users still sign in to the IdP itself, with their password and second factor. The directory only says who is there.

It never makes an admin, never changes the email or username of one, and never blocks the last one.

## Before you start

- **The user name is what people sign in with:** their mailbox, where the invitation goes, or a username for somebody who has none. Entra ID sends the user principal name by default, which is not always a mailbox: map `userName` to `mail`. Other addresses are ignored.
- **Groups with a name that exists here** are refused. Rename one of the two, or delete the group in the IdP after noting its services.
- **Create the token** in the console under Directory, for at most a year, and enter it at once: it is shown only once. Every admin gets a mail 14 days before it ends.

## Who has no mailbox

With an `@` the user name is an email, and without one a username, such as a staff number: up to 64 letters A to Z, digits, dots, hyphens and underscores, with a letter or a digit first. Upper and lower case do not matter, leading zeros do.

- **You hand over a QR code.** No mail reaches such a user, so the overview of the console tells who waits for one and leads to the page that makes them.
- **Somebody who is there already** is found by either login and keeps both. From then on the directory finds them only by the one it gave.
- **A username in place of the mailbox** takes the email away, and the old mailbox gets a notice. Links sent there stop working. The password and the second factor stay.
- **A mailbox in place of the username** is added, and the username works on. The user reads of it at a later login.

## Entra ID

1. Under Enterprise applications create an application of your own, one that is not in the gallery.
2. Under Provisioning choose Automatic, enter the SCIM address of the console as the tenant URL and the token as the secret token, and test the connection.
3. In the mapping of users set the source of `userName` to `mail`. With people who have no mailbox use an expression that falls back to their number, `Coalesce([mail],[employeeId])`.
4. Assign users and groups to the application and start provisioning. Entra ID syncs about every 40 minutes.

## Okta

1. Create an app integration and enable SCIM provisioning in its settings.
2. Enter the SCIM address of the console as the base URL, `userName` as the unique identifier and HTTP Header with the token as the authentication.
3. Allow it to create, update and deactivate users. With people who have no mailbox map the user name to an expression that falls back to their number, `user.email != "" AND user.email != null ? user.email : user.employeeNumber`.
4. Assign people under Assignments and push groups under Push Groups.

## When something is refused

The directory shows the answer in its log. A refused token says nothing more than `401`.

| Answer | Meaning |
|---|---|
| `401` | The token is wrong, revoked or ended |
| `403` | The plan does not include a directory, or it holds no more users |
| `409` | The email, the username, the external ID or the group name is there already |
| `400` with `mutability` | The change would touch the email or username of an admin |
| `400` with `invalidValue` | The user name is neither an address nor a username, a member is no user, or the last admin would be blocked |
| `413`, `429` | A body over 1 MiB, or more than 3,000 calls of one kind a minute |

## Without a directory

Bring many users in once from a file, in the console under Users. It has to be CSV in UTF-8, at most 2 MiB and 10,000 rows, with commas or semicolons between the columns:

```csv
email,username,name,groups
ada@example.com,,Ada Lovelace,Sales;Staff
,00123,Grace Hopper,Factory
```

- The header names `email`, `username` or both, and each row holds at least one of the two. `name` and `groups` are optional.
- Somebody without an email signs in with a username, such as a staff number: up to 64 letters A to Z, digits, dots, hyphens and underscores, with a letter or a digit first. Upper and lower case do not matter.
- Spreadsheets drop leading zeros and turn `00123` into `123`, which is another username. Format the column as text before you fill it in, and import a CSV file with this column as text instead of opening it.
- Groups are separated by `;`, so put them in quotes when the columns are separated by `;` too. Spreadsheets do that by themselves.
- The file is checked first, and you see what it would do. Nobody is added before you start it, and an import nobody starts is given up after a day.
- Whoever is new and has an email gets an invitation by mail. For those without one, the finished import leads to the page that makes QR codes for up to a hundred at a time and prints a sheet for each, to hand over in person.
- Who is there is found by the email or the username. They get the name, join the groups of the file, and get the username if they have none. An empty field changes nothing.
- A row is left out when its email and its username belong to different users, when the user has another username or email than the file says, or when it brings an email for a user who has none. Change a username in the console. Only the user adds or changes an email, so that a file never hands an account to a mailbox.
- Each user has one row. A second row with the same email or username, or about the same user, is left out.
- A group that does not exist is created. It opens no service until you say so, but an existing group opens its services to everybody the file adds.
- It never blocks or erases anybody, makes no admin and takes nobody out of a group. The same file can be imported again.
- Up to 100 rows are applied every 10 seconds. You can close the page and stop the import at any time.

## Leaving a directory

Disconnect it in the console, on every plan. Every token ends, and you manage users and groups here again. Whom the directory blocked stays blocked until you unblock them.
