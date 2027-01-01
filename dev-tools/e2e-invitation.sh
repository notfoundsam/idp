#!/usr/bin/env bash
# Gives the e2e tests fresh invitations, since each one works once. Every contact below is re-invited as an admin of its tenant, which
# first creates the user and later turns it back into an invited admin without factors. The `reinvite-local` command of `worker`
# requests the re-invites of `acme` and `globex` and approves them as a second operator would, after it settled what an earlier run
# left pending. Older mails to an address go first, so a test finds the new one. Mailpit keeps mail only until it is recreated, which
# this also covers. `globex` stays on FREE with a user limit of 1, below the three admins it gets here, so a test finds it over the
# limit as after a downgrade, and with the grant of its own address. That test erases `deputy@globex.test`, so it needs this run before
# each run. The operators of `ops` come from the `local-operators` command of `worker`, which puts each address back to invited without
# passkeys, and `worker` mails each a new enrolment link.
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

# Requests and approves the re-invites of the addresses after each tenant id.
reinvite_local() {
  for argument in "$@"; do
    [[ "$argument" != *@* ]] || forget_mail "$argument"
  done
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    worker java -jar /app/service.jar reinvite-local "$@"
}

# The operators of the e2e specs of `ops`.
local_operators() {
  for email in "$@"; do
    forget_mail "$email"
  done
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    worker java -jar /app/service.jar local-operators "$@"
}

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
  # A request an earlier run left pending would stop this one. A refusal belongs to that run, and the approver rejects what it refuses.
  if [ "$(sql "select count(*) from platform.tenant_requests where status = 'PENDING'")" != 0 ]; then
    approve_local || true
  fi
  cli request-entitlements "$globex" FREE "${grants[@]}" --limit MAX_USERS=1
  approve_local
fi

acme="$(tenant_of acme.$IDP_DOMAIN)"
acme_admins=(invitee@acme.test passkey@acme.test account@acme.test admin@acme.test services@acme.test mobile@acme.test axe@acme.test
  directory@acme.test import@acme.test provisioning@acme.test expenses@acme.test handover@acme.test printing@acme.test
  floor@acme.test)
globex_admins=(admin@globex.test deputy@globex.test mobile@globex.test)
since="$(sql "select now()")"
reinvite_local "$acme" "${acme_admins[@]}" "$globex" "${globex_admins[@]}"
await_reinvites "$since"

local_operators operator@ops.test onboarding@ops.test approver@ops.test changes@ops.test reviewer@ops.test vetoer@ops.test scheduler@ops.test publisher@ops.test curator@ops.test
