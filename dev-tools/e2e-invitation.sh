#!/usr/bin/env bash
# Gives the e2e tests fresh invitations, since each one works once. Every contact below is re-invited as an admin of its tenant, which
# first creates the user and later turns it back into an invited admin without factors. The operator CLI requests the re-invites of
# `acme` and `globex`, and the local approver of `worker` approves them as a second operator would. Older mails to an address go
# first, so a test finds the new one. Mailpit keeps mail only until it is recreated, which this also covers. `globex` stays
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

# A re-invite takes effect idp.ops.change-delay after its approval, and `worker` erases its contact once it invited the admin, so the
# mails exist once no re-invite waits any more. One that failed meanwhile invites nobody.
await_reinvites() {
  local since=$1
  for _ in $(seq 1 60); do
    if [ "$(sql "select count(*) from platform.tenant_requests where kind = 'REINVITE' and (status = 'SCHEDULED' or (status = 'APPROVED' and contact_domain is not null))")" = 0 ]; then
      if [ "$(sql "select count(*) from platform.tenant_requests where kind = 'REINVITE' and status = 'FAILED' and decided_at >= '$since'")" != 0 ]; then
        echo "a re-invite failed, see platform.tenant_requests" >&2
        exit 1
      fi
      return
    fi
    sleep 1
  done
  echo "the re-invites did not take effect within a minute" >&2
  exit 1
}

reinvite() {
  local domain=$1 contact=$2 tenant
  tenant="$(tenant_of "$domain")"
  forget_mail "$contact"
  cli request-reinvite "$tenant" "$contact"
}

# Each request starts a JVM of its own, so those of one call run side by side. A few at a time fit the runner of CI.
reinvite_all() {
  local domain=$1 contact pids=() pid
  shift
  for contact in "$@"; do
    reinvite "$domain" "$contact" &
    pids+=($!)
  done
  for pid in "${pids[@]}"; do
    wait "$pid"
  done
}

# The operators of the e2e specs of `ops`.
local_operators() {
  for email in "$@"; do
    forget_mail "$email"
  done
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    worker java -jar /app/service.jar local-operators "$@"
}

# A refusal here belongs to an earlier run, and the approver rejects what it refuses, so the run goes on.
approve_local || true

since="$(sql "select now()")"
reinvite_all acme.$IDP_DOMAIN invitee@acme.test passkey@acme.test account@acme.test admin@acme.test
reinvite_all acme.$IDP_DOMAIN services@acme.test mobile@acme.test axe@acme.test directory@acme.test import@acme.test provisioning@acme.test
reinvite_all globex.$IDP_DOMAIN admin@globex.test deputy@globex.test mobile@globex.test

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
await_reinvites "$since"

local_operators operator@ops.test onboarding@ops.test approver@ops.test changes@ops.test reviewer@ops.test vetoer@ops.test scheduler@ops.test publisher@ops.test curator@ops.test
