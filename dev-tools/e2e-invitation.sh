#!/usr/bin/env bash
# Gives the e2e tests fresh invitations, since each one works once. The operator CLI reinvites every contact below as an admin of its
# tenant, which first creates the user and later turns it back into an invited admin without factors. So `operator@ops-sso.test`
# loses the passkeys it had. Older mails to an address go first, so a test finds the new one. Mailpit keeps mail only until it is
# recreated, which this also covers. `globex` stays on FREE with a user limit of 1, below the three admins it gets here, so a test
# finds it over the limit as after a downgrade. That test erases `deputy@globex.test`, so it needs this run before each run.
set -euo pipefail

cd "$(dirname "$0")/.."
source dev-tools/domains.sh
ca="${CAROOT:-$(mkcert -CAROOT)}/rootCA.pem"

tenant_of() {
  local domain=$1 tenant
  tenant="$(docker compose exec -T postgres psql -U postgres -d idp -tAc \
    "select tenant_id from platform.tenant_domains where domain = '$domain'")"
  [ -n "$tenant" ] || { echo "$domain is not provisioned, run make up" >&2; exit 1; }
  echo "$tenant"
}

cli() {
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    ops java -jar /app/service.jar cli "$@"
}

reinvite() {
  local domain=$1 contact=$2 tenant
  tenant="$(tenant_of "$domain")"

  curl --fail --silent --show-error --max-time 10 --cacert "$ca" -o /dev/null -X DELETE \
    "https://mail.$IDP_DOMAIN/api/v1/search?query=to:%22$contact%22"

  cli reinvite "$tenant" "$contact"
}

reinvite acme.$IDP_DOMAIN invitee@acme.test
reinvite acme.$IDP_DOMAIN passkey@acme.test
reinvite acme.$IDP_DOMAIN account@acme.test
reinvite acme.$IDP_DOMAIN admin@acme.test
reinvite acme.$IDP_DOMAIN services@acme.test
reinvite acme.$IDP_DOMAIN mobile@acme.test
reinvite acme.$IDP_DOMAIN language@acme.test
reinvite acme.$IDP_DOMAIN axe@acme.test
reinvite ops-sso.$IDP_DOMAIN operator@ops-sso.test
reinvite ops-sso.$IDP_DOMAIN outsider@ops-sso.test
reinvite ops-sso.$IDP_DOMAIN onboarding@ops-sso.test
reinvite globex.$IDP_DOMAIN admin@globex.test
reinvite globex.$IDP_DOMAIN deputy@globex.test
reinvite globex.$IDP_DOMAIN mobile@globex.test
globex="$(tenant_of globex.$IDP_DOMAIN)"
cli limit "$globex" MAX_USERS 1
