#!/usr/bin/env bash
# Sets up the synthetic tenant of the release smoke test locally, the way docs/release.md does it once per environment: the operator
# CLI requests release-smoke on the plan HUB with its own subdomain, since the console registers an SP, invites and assigns, and the
# local approver of `worker` approves as a second operator would. Then dev-tools/release-smoke.mjs walks what a person does in the
# console. The login of the synthetic user lands in dev-tools/release-smoke/login.json, which `make smoke-sso` hands the smoke test. A
# second run with that file in place changes nothing, so delete it to set the tenant up again, for example after `make clean`.
set -euo pipefail

cd "$(dirname "$0")/.."
domain="release-smoke.${IDP_DOMAIN:-idp.test}"
admin=admin@release-smoke.test
login=dev-tools/release-smoke/login.json
# idp.tenants.cache-ttl of app, in seconds
tenant_cache_ttl=30

if [ -f "$login" ]; then
  echo "$login exists, delete it to set the synthetic tenant up again"
  exit 0
fi
mkdir -p "$(dirname "$login")"

cli() {
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN ops java -jar /app/service.jar cli "$@"
}

# Approves every pending request as local-seed-approver, see "Operator" in dev-tools/README.md.
approve_local() {
  docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    worker java -jar /app/service.jar approve-local
}

sql() {
  docker compose exec -T postgres psql -U postgres -d idp -tAc "$1"
}

# A request an earlier run left pending, such as the creation below, is settled first, so it stops no request here. A refusal there
# belongs to that run, and the approver rejects what it refuses, so the run goes on.
approve_local || true

if [ -z "$(sql "select tenant_id from platform.tenant_domains where domain = '$domain'")" ]; then
  cli request-tenant "Release smoke test" "$admin" HUB --subdomain release-smoke
  approve_local
fi
for _ in $(seq 1 60); do
  tenant="$(sql "select tenant_id from platform.tenant_domains where domain = '$domain'")"
  [ -n "$tenant" ] && [ "$(sql "select status from platform.tenants where id = '$tenant'")" = ACTIVE ] && break
  sleep 2
done
[ -n "$tenant" ] || { echo "release-smoke was not provisioned" >&2; exit 1; }
if [ "$(sql "select plan from platform.tenants where id = '$tenant'")" != HUB ]; then
  cli request-entitlements "$tenant" HUB
  approve_local
  # app may still hold the tenant on its former plan until its tenant cache expires.
  sleep "$tenant_cache_ttl"
fi

# A fresh invitation of the first admin, so the run needs no password from before. It takes effect idp.ops.change-delay after its
# approval, and `worker` erases its contact once it invited the admin.
since="$(($(date +%s) * 1000))"
cli request-reinvite "$tenant" "$admin"
approve_local
for _ in $(seq 1 60); do
  state="$(sql "select status || ' ' || (contact_domain is null) from platform.tenant_requests where kind = 'REINVITE' and tenant_id = '$tenant' order by created_at desc limit 1")"
  [ "$state" = "APPROVED true" ] && break
  case "$state" in FAILED* | VETOED*) echo "the re-invite of release-smoke is $state" >&2; exit 1 ;; esac
  sleep 1
done
[ "$state" = "APPROVED true" ] || { echo "the re-invite of release-smoke did not take effect" >&2; exit 1; }

cp "${CAROOT:-$(mkcert -CAROOT)}/rootCA.pem" dev-tools/certs/rootCA.pem
docker compose run --rm --no-deps release-smoke node dev-tools/release-smoke.mjs \
  --host "$domain" --admin "$admin" --since "$since" --out "$login"
