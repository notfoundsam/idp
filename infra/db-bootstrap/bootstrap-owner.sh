#!/bin/sh
# Runs on a new database in AWS as its master user, which is no superuser, and does what dev-tools/postgres/init.sql does locally,
# but without passwords: a member of rds_iam logs in with a token of IAM alone. idp_owner hands that role on to the runtime roles,
# which the platform migration creates, and provisioner has it through idp_owner.
# Whoever creates a role becomes a member of it, so the master user itself ends up in rds_iam. A repeat, which changes nothing, then
# needs a token in PGPASSWORD instead of the password.
set -eu

export PGSSLMODE="${PGSSLMODE:-verify-full}"
if [ -n "${DB_TLS_CA:-}" ]; then
  umask 077
  printf '%s\n' "$DB_TLS_CA" > "${TMPDIR:-/tmp}/db-ca.pem"
  export PGSSLROOTCERT="${TMPDIR:-/tmp}/db-ca.pem"
fi

psql -v ON_ERROR_STOP=1 -q <<'SQL'
BEGIN;
SELECT 'CREATE ROLE idp_owner LOGIN CREATEROLE' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'idp_owner') \gexec
GRANT rds_iam TO idp_owner WITH ADMIN OPTION;
-- `provisioner` joins idp_owner to run DDL, and a role cannot grant itself.
SELECT 'CREATE ROLE provisioner LOGIN NOINHERIT IN ROLE idp_owner'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'provisioner') \gexec
-- Handing the database over needs the right to become its new owner, which the master user holds only for this step.
GRANT idp_owner TO CURRENT_USER WITH INHERIT FALSE, SET TRUE;
SELECT format('ALTER DATABASE %I OWNER TO idp_owner', current_database()) \gexec
REVOKE idp_owner FROM CURRENT_USER;
COMMIT;
SQL
