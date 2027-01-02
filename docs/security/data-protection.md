# Data protection

Every piece of data the IdP keeps falls into one class below, and the class sets how it is stored, kept, logged and reached. A new field takes the class of what it holds. When a field fits none, a new class goes here first.

Everything travels over TLS: browsers to CloudFront and the ALB, services to Postgres, Valkey, KMS, S3 and SMTP. The classes below differ only at rest.

## Classes

| Class | What it holds | Examples |
|---|---|---|
| Key material | Keys that open other data | KEKs in KMS, the tenant key, user keys (`user_keys`), SAML signing keys, the platform KEK |
| Credentials | What proves a person or a browser | Password hashes, TOTP secrets, recovery codes, passkey public keys, session and device tokens, invitation, reset and email change tokens, operator passkeys and enrolment tokens |
| Personal data | What names or reaches a person of a customer | Email, username, name, phone, SP attributes, IP and User-Agent of a session, the login typed into a flow, the file of a user import, the ID of an account in a service of the tenant, IP and details of an audit record |
| Customer configuration | What a tenant admin sets | Policies, SP registrations and their metadata, groups of users with their names and descriptions, names of directory tokens, assignments to SPs |
| Platform records | What the operator works with | Tenant names and subdomains, statuses, plans, feature grants and limit overrides, tenant requests with their contacts, operators with their display names and emails, operator changes, the operator journal |
| Identifiers | Random IDs that name nothing by themselves | Tenant, user and SP IDs, outbox events, the erasure journal |

## Requirements

### Key material

- Never leaves KMS as a KEK. The tenant key is stored wrapped by the tenant KEK, user keys and SAML keys wrapped by keys below it.
- Unwrapped keys live only in memory, at most for the cache TTL of `KeyHierarchy`.
- Destroying a key is how data is erased: a user key goes with the user, the tenant KEKs with the tenant. After a move to another KMS a tenant keeps its previous KEK for `KMS_PREVIOUS_KEK_RETENTION`, 35 days by default and 45 in AWS, so backups taken before the move still open, see [crypto-inventory.md](crypto-inventory.md).
- Only `app`, `worker` and the recovery run of `migrator` after a restore may call `Decrypt` on tenant KEKs, and only `worker` and the recovery run may delete one. `ops` and the CLI may only `Encrypt` with the platform KEK, which only `worker` decrypts.
- Never logged, never in an event, never in an API response.

### Credentials

- Stored only in a form that cannot log anyone in: Argon2id for passwords, SHA-256 for tokens and recovery codes, the TOTP secret encrypted with the user key. Passkeys keep only the public key.
- Tokens are single use and short lived: invitations and operator enrolments 72 hours, reset and email change 1 hour, a reset that an admin hands over 24 hours, flows 15 minutes, sessions at most the absolute timeout of the policy. A device token is the exception: its browser keeps presenting it, and it stays for 90 days after the last full login with MFA or a passkey, at most 20 per user. Cleanup jobs delete what has expired. An expired enrolment token of an operator stays, refused, until the operator enrols, is re-enrolled or is removed.
- A token travels in a URL fragment or a request body, never in a query string. The answer to an admin holds it once, for a user without an email, and is `no-store`. From there it goes to a screen or on paper as a QR code, next to the name and the username. Such a sheet opens the account of its user alone, until somebody uses it, an admin makes another or 72 hours pass.
- Never logged, never in a trace and never in an audit record, not even as a hash.

### Personal data

- Encrypted field by field with AES-256-GCM under the key of its owner. The associated data names the field and the row, so a ciphertext copied elsewhere does not decrypt.
- Lookup by email or username goes through a blind index, an HMAC under a key derived from the tenant key, with a prefix that tells the two apart.
- An admin sees the logins and names of the whole tenant in lists, and the logins in the audit log. How fast is limited, and the journal keeps that a list was read, see [ADR-023](../adr/023-the-list-of-users.md).
- An audit record keeps the IP and details under the key of the actor, so erasing a user also erases what they left in the journal, but not what others did to them. The reference of a refused or failed login stays in the clear, since it is random and names nobody.
- Erasing a user deletes the row and the user key at once. Copies in backups become unreadable with the key and expire with the backups after 30 days. The erasure journal brings the erasure back after a restore, see [restore-runbook.md](restore-runbook.md).
- What changed in how a user without an email signs in is kept in `user_notices` with its kind and time, under the ID of the user and in clear: it names nobody. It goes when the user confirms it, after 90 days, or with the user.
- An address is never made up for a user without an email, so a service that needs one gets nothing about them.
- A service an admin connected gets the address and the name of everybody with access to it, and the persistent NameID it knows them by. The ID it answers with may be the address, so it is sealed under a key derived from the tenant key. The key of the user will not do: it goes with an erasure, and the call that deletes the account needs the ID after that. The row goes once the service deleted the account, after 30 days at the latest.
- The file of a user import names many people who have no key yet, so it is sealed under a key derived from the tenant key. It goes when the import ends, or a day after its last step. Its report holds rows, counts and names of groups, and goes after 30 days. A user erased while an import is open stays in its file until then.
- Never in logs, events, exception messages, metrics or traces. Logs, events and traces carry IDs only.
- Reached only inside the transaction of its tenant, under the role of that tenant. `ops` cannot reach it.

### Customer configuration

- Stored in the tenant schema, in plain columns where it holds no personal data.
- Changes go through `AuditLog` with the acting admin.
- Lives as long as the tenant.

### Platform records

- The contact of a tenant request is encrypted with the platform KEK, and the row keeps its domain beside it. `ops` sees only the domain, and `worker` erases both, for a new tenant once it is active and for a re-invite once the invitation is sent. `ops` erases them when an operator rejects or cancels the request. A trigger lets no role change a contact after the submit, only erase it. The request itself stays as history.
- The operator journal is append-only for `ops` and holds no customer data.
- The display names and emails of operators, and those an operator change asks to add, are stored in plain text, unique in lower case among operators not removed. They are staff data of the platform, not personal data of a customer: approvers must see the whole address an enrolment link goes to, and only `ops` and the enrolment mail of `worker` read them. No erasure applies, and a removed operator keeps its row as history, since the journal, tenant requests and approvals name it by its ID.
- Subdomains of deleted tenants stay taken, so no new tenant inherits the trust of SPs and users in an old host.

### Identifiers

- Random UUIDs, never reused. A user who comes back by the same address gets a new ID, so an SP cannot mistake them for the erased account.
- Free to appear in logs, events, metrics, traces and the erasure journal.
- The erasure journal keeps them for the backup retention plus a margin, under Object Lock.
- A persistent SAML NameID is 256 random bits per user and SP, never the user ID. It goes with the user and with the SP. A product that stops keeps the NameIDs of its users, so they return under the same ones.

### Released to Service Providers

- A Response carries the NameID and the attributes an admin released for that SP, none by default. The fields that are not released are not decrypted.
- A product of the platform receives what the catalog says, by a change that operators approved, and the admin reads it on the card of the service before assigning anyone.
- The backend of a product gives the IdP an address or a username and a name, and gets the subject and the status of that user. It learns that the login was known when the answer is `200`, and nothing else about the person.
- The directory of a customer gives the IdP the email or username, name and external ID of its users, each sealed with the key of the user, and reads them back. Everything else it sends is dropped unread.
- An assertion lives five minutes and names one SP as its audience.

## Deleting a tenant

Offboarding waits 30 days after the operator starts it, then destroys the KEK and a previous one left by a move, which makes the tenant's data in every backup unreadable, and drops the schema and its role. The tenant row stays as `DELETED` with its ID and subdomain, and holds no personal data.
