#!/usr/bin/env bash
# Gives the e2e tests fresh invitations, since each one works once. Every contact below is re-invited as an admin of its tenant, which
# first creates the user and later turns it back into an invited admin without factors. So `operator@ops-sso.test` loses the passkeys
# it had. The operator CLI requests the re-invites of `acme` and `globex`, and the local approver of `worker` approves them as a second
# operator would. The operators of `ops-sso` come back through the break-glass of the CLI, which needs no approval. Older mails to an
# address go first, so a test finds the new one. Mailpit keeps mail only until it is recreated, which this also covers. `globex` stays
# on FREE with a user limit of 1, below the three admins it gets here, so a test finds it over the limit as after a downgrade, and
# with the grant of its own address. That test erases `deputy@globex.test`, so it needs this run before each run. A request an earlier
# run left pending is settled first, so it stops no request below. The operators of `ops` come from the `local-operators` command of
# `worker`, which puts each address back to invited without passkeys, and `worker` mails each a new enrolment link.
set -euo pipefail

cd "$(dirname "$0")/.."
source dev-tools/domains.sh
ca="${CAROOT:-$(mkcert -CAROOT)}/rootCA.pem"

sql() {
  docker compose exec -T postgres psql -U postgres -d idp -tAc "$1"
}

tenant_of() {
  local domain=$1 tenant
  tenant="$(sql "select tenant_id from platform.tenant_domains where domain = '$domain'")"
  [ -n "$tenant" ] || { echo "$domain is not provisioned, run make up" >&2; exit 1; }
  echo "$tenant"
}

cli() {
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    ops java -jar /app/service.jar cli "$@"
}

# Approves every pending request as local-seed-approver, see "Operator" in dev-tools/README.md.
approve_local() {
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    worker java -jar /app/service.jar approve-local
}

forget_mail() {
  curl --fail --silent --show-error --max-time 10 --cacert "$ca" -o /dev/null -X DELETE \
    "https://mail.$IDP_DOMAIN/api/v1/search?query=to:%22$1%22"
}

reinvite() {
  local domain=$1 contact=$2 tenant
  tenant="$(tenant_of "$domain")"
  forget_mail "$contact"
  cli request-reinvite "$tenant" "$contact"
}

# The operators of the e2e specs of `ops`.
local_operators() {
  for email in "$@"; do
    forget_mail "$email"
  done
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    worker java -jar /app/service.jar local-operators "$@"
}

reinvite_operator() {
  forget_mail "$1"
  cli reinvite-service-admin "$1"
}

# A refusal here belongs to an earlier run, and the approver rejects what it refuses, so the run goes on.
approve_local || true

reinvite acme.$IDP_DOMAIN invitee@acme.test
reinvite acme.$IDP_DOMAIN passkey@acme.test
reinvite acme.$IDP_DOMAIN account@acme.test
reinvite acme.$IDP_DOMAIN admin@acme.test
reinvite acme.$IDP_DOMAIN services@acme.test
reinvite acme.$IDP_DOMAIN mobile@acme.test
reinvite acme.$IDP_DOMAIN language@acme.test
reinvite acme.$IDP_DOMAIN axe@acme.test
reinvite globex.$IDP_DOMAIN admin@globex.test
reinvite globex.$IDP_DOMAIN deputy@globex.test
reinvite globex.$IDP_DOMAIN mobile@globex.test

# The target of an entitlement request is the whole state, so it names the grants globex keeps besides its own address.
globex="$(tenant_of globex.$IDP_DOMAIN)"
limit="$(sql "select value from platform.tenant_limit_overrides where tenant_id = '$globex' and limit_name = 'MAX_USERS'")"
features="$(sql "select feature from platform.tenant_feature_grants where tenant_id = '$globex' and feature <> 'CUSTOM_SUBDOMAIN' order by feature")"
own_address="$(sql "select count(*) from platform.tenant_feature_grants where tenant_id = '$globex' and feature = 'CUSTOM_SUBDOMAIN'")"
if [ "$limit" != 1 ] || [ "$own_address" != 1 ]; then
  grants=(--grant CUSTOM_SUBDOMAIN)
  for feature in $features; do
    grants+=(--grant "$feature")
  done
  cli request-entitlements "$globex" FREE "${grants[@]}" --limit MAX_USERS=1
fi
approve_local

reinvite_operator operator@ops-sso.test
reinvite_operator outsider@ops-sso.test
reinvite_operator onboarding@ops-sso.test
reinvite_operator approver@ops-sso.test

local_operators operator@ops.test onboarding@ops.test approver@ops.test
