# ADR-005: Database roles and connections

## Status

Accepted

## Decision

- **Owner:** `idp_owner` owns every schema and holds `CREATEROLE`. `migrator` runs as it, and the provisioner in `worker` connects with the role `idp_owner` to create tenant schemas.
- **Tenant role:** every tenant schema has a `NOLOGIN` role with the same name, `tenant_<uuid>`. It gets DML on its own schema, `USAGE` on `platform` and `INSERT` on `platform.outbox`, and nothing else.
- **Runtime roles:** `app_runtime`, `worker_runtime` and `ops_runtime` log in with `NOINHERIT`. `app_runtime` and `worker_runtime` are granted every tenant role `WITH INHERIT FALSE, SET TRUE`, so they reach tenant data only through `SET LOCAL ROLE`. `ops_runtime` gets no tenant role and only the `platform` tables it needs.
- **Platform access:** code reads and writes `platform` through `PlatformTransaction`. Grants are per table and per runtime, so `app` only reads tenants and their domains.
- **Connections:** every program connects to Postgres directly, and `app`, `worker` and `ops` keep a pool of 10 connections per task. Every setting the code makes is `SET LOCAL` and ends with its transaction. The exception is `statement_timeout` and `idle_in_transaction_session_timeout`, set on each runtime role itself. `idp_owner` and `provisioner` have none. The runtimes connect with `prepareThreshold=0`.
- **Logins:** in AWS every role logs in with a token of IAM that the task role signs for that role alone, and no role has a password. `rds_iam` comes to `idp_owner` from the bootstrap, to `provisioner` through `idp_owner`, and to the runtime roles from the platform migration. The local environment uses passwords.
- **Migrations:** all platform and tenant migrations and the generated jOOQ code live in `backend/db`.

## Rationale

The database, not the application, decides which tenant a transaction can touch. A tenant role holds no rights outside its schema, and a runtime that does not inherit it has no tenant rights until it switches for one transaction. A bug that forgets the switch fails on missing rights instead of reading the wrong tenant. Postgres checks `SET ROLE` against the session user, so code that can run arbitrary SQL as `app_runtime` can still switch to any tenant. Parameterised jOOQ queries guard that path.

`SET LOCAL` keeps a pooled connection clean for the next tenant, which is what lets hundreds of tenants share one pool. For the same reason Postgres prepares no statement: a plan it keeps for the schema of one tenant is of no use to the next. One migrations module means `migrator` and `worker` always see every file, and a per-module history would add ordering problems without any isolation gain, since every tenant schema runs the same set.

A timeout on the role holds for every connection of a runtime, whatever its client sets, so a stuck query frees its connection of the pool. Long work therefore runs in `worker` in short transactions. Migrations and the DDL of provisioning may take longer than any request, so their roles stay unlimited.

A pooler between the services and Postgres would multiplex nothing: the five tasks of an environment hold 50 connections and twice that during a release, where the database takes hundreds. It would cost an image to patch, a certificate, a hop to lose, and passwords, since PgBouncer logs in with those alone. When the tasks outgrow the database, RDS Proxy fits in without a change of the code, because it does not pin a connection for `SET LOCAL` or a lock of a transaction.

A token lives 15 minutes and is signed inside the task, so there is no credential to store, rotate or leak, and who may log in as whom is a right in IAM. Postgres checks it only at the login, so a connection outlives its token.
