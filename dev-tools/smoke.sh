#!/usr/bin/env bash
# Uses --resolve, so it does not depend on /etc/hosts.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/domains.sh"
CA="${CAROOT:-$(mkcert -CAROOT)}/rootCA.pem"
failed=0

check() {
  local name="$1"
  shift
  if "$@" >/dev/null 2>&1; then
    echo "ok   $name"
  else
    echo "FAIL $name"
    failed=1
  fi
}

# grep -q leaves at the first match, and a curl that still writes fails with it under pipefail. This reads to the end first.
has() {
  local text
  text="$(cat)"
  grep -q "$@" <<<"$text"
}

status() {
  local host="$1" path="$2"
  curl -s -o /dev/null -w '%{http_code}' --cacert "$CA" --resolve "$host:443:127.0.0.1" "https://$host$path"
}

expect_status() {
  [ "$(status "$1" "$2")" = "$3" ]
}

http_redirects() {
  [ "$(curl -s -o /dev/null -w '%{redirect_url}' --resolve mail.$IDP_DOMAIN:80:127.0.0.1 http://mail.$IDP_DOMAIN/)" = "https://mail.$IDP_DOMAIN/" ]
}

# Spring answers with a JSON 404, Traefik with plain text, and the tenant filter with an empty body.
reaches_spring() {
  curl -s --cacert "$CA" --resolve "$1:443:127.0.0.1" "https://$1/api" -H 'Accept: application/json' | has '"status":404'
}

login_page_has_policy() {
  curl -s -D - -o /dev/null --cacert "$CA" --resolve acme.$IDP_DOMAIN:443:127.0.0.1 https://acme.$IDP_DOMAIN/login/ |
    has -i "^content-security-policy: default-src 'none'; script-src 'self';"
}

ops_pages_have_policy() {
  local headers
  headers="$(curl -s -D - -o /dev/null --cacert "$CA" --resolve ops.$IDP_DOMAIN:443:127.0.0.1 https://ops.$IDP_DOMAIN/enrol)"
  grep -q '^HTTP/[0-9.]* 200' <<<"$headers" && grep -qi "^content-security-policy: default-src 'none'; script-src 'self';" <<<"$headers"
}

# The cases the CloudFront Function is tested on, against nginx itself.
spa_routes_on_nginx() {
  docker compose run --rm --no-deps nginx-config node /infra/web/check-nginx.mjs http://nginx
}

root_leads_to_console() {
  [ "$(curl -s -o /dev/null -w '%{redirect_url}' --cacert "$CA" --resolve acme.$IDP_DOMAIN:443:127.0.0.1 https://acme.$IDP_DOMAIN/)" = "https://acme.$IDP_DOMAIN/console/" ]
}

# A healthy container is not routed yet: Traefik picks it up about a second later. The hosts of the products take longer: Traefik asks
# scim for them, which starts last, and the pauses between its attempts grow to half a minute meanwhile.
wait_for_routes() {
  for _ in $(seq 1 90); do
    reaches_spring acme.$IDP_DOMAIN && reaches_spring ops.$IDP_DOMAIN && expect_status acme.$IDP_DOMAIN /login/ 200 &&
      expect_status time-clock.$IDP_DOMAIN / 200 && return
    sleep 1
  done
}

unknown_tenant_refused() {
  local host=nobody.$IDP_DOMAIN
  [ "$(status "$host" /api)" = "404" ] &&
    [ -z "$(curl -s --cacert "$CA" --resolve "$host:443:127.0.0.1" "https://$host/api")" ]
}

bao() {
  docker compose exec -T -e BAO_ADDR=http://127.0.0.1:8200 -e BAO_TOKEN=local-dev-token openbao bao "$@"
}

transit_roundtrip() {
  bao write -f transit/keys/smoke >/dev/null
  local cipher
  cipher=$(bao write -field=ciphertext transit/encrypt/smoke plaintext="$(printf 'smoke' | base64)")
  [ "$(bao write -field=plaintext transit/decrypt/smoke ciphertext="$cipher" | base64 -d)" = "smoke" ]
}

ops_encrypts_only() {
  local cipher
  cipher=$(bao write -field=ciphertext transit/encrypt/platform-contacts plaintext="$(printf 'smoke' | base64)")
  docker compose exec -T -e BAO_ADDR=http://127.0.0.1:8200 -e BAO_TOKEN=local-ops-token openbao \
    bao write -field=ciphertext transit/encrypt/platform-contacts plaintext="$(printf 'smoke' | base64)" &&
    ! docker compose exec -T -e BAO_ADDR=http://127.0.0.1:8200 -e BAO_TOKEN=local-ops-token openbao \
      bao write transit/decrypt/platform-contacts ciphertext="$cipher"
}

signing_keys_published() {
  curl -s --cacert "$CA" --resolve "acme.$IDP_DOMAIN:443:127.0.0.1" "https://acme.$IDP_DOMAIN/api/product/keys" | has '"alg":"ES256"'
}

platform_migrated() {
  [ "$(docker compose exec -T postgres psql -U postgres -d idp -tAc 'select count(*) from platform.flyway_schema_history where success')" -gt 0 ]
}

runtime_role_connects() {
  docker compose exec -T -e PGPASSWORD=app_runtime postgres psql -h postgres -U app_runtime -d idp -tAc 'select count(*) from platform.tenants' | has '^[0-9]'
}

health() {
  docker compose exec -T "$1" java -cp /app/service.jar idp.healthcheck.HealthCheck http://localhost:8081/actuator/health
}

# The image of the services holds a JVM and nothing to run a command with.
no_shell() {
  docker compose exec -T app java -version && ! docker compose exec -T app sh -c true
}

lgtm_running() {
  [ -n "$(docker compose --profile '*' ps -q --status running lgtm 2>/dev/null)" ]
}

# Spans leave in batches every five seconds, and the checks above have just sent the requests. A service that has just started
# takes longer for its first batch.
traces_reach_tempo() {
  for _ in $(seq 1 30); do
    docker compose --profile '*' exec -T lgtm curl -s -G http://127.0.0.1:3200/api/search \
      --data-urlencode "q={ resource.service.name = \"$1\" }" | has '"traceID"' && return
    sleep 1
  done
  return 1
}

# Metrics leave once a minute, so the first export of a service that has just started can take that long. The percentiles of the
# dashboard need the latency of requests as a native histogram.
requests_reach_prometheus() {
  for _ in $(seq 1 75); do
    docker compose --profile '*' exec -T lgtm curl -s -G http://127.0.0.1:9090/api/v1/query \
      --data-urlencode "query=histogram_count(http_server_requests_milliseconds{service_name=\"$1\"})" | has '"result":\[{' && return
    sleep 1
  done
  return 1
}

logs_reach_loki() {
  for _ in $(seq 1 30); do
    docker compose --profile '*' exec -T lgtm curl -s -G http://127.0.0.1:3100/loki/api/v1/query_range \
      --data-urlencode "query={service_name=\"$1\"}" --data-urlencode 'limit=1' | has '"values":\[\[' && return
    sleep 1
  done
  return 1
}

# /api of a subdomain would go to app without the priority of the router of Grafana.
grafana_health() {
  curl -s --cacert "$CA" --resolve grafana.$IDP_DOMAIN:443:127.0.0.1 https://grafana.$IDP_DOMAIN/api/health | has '"database": "ok"'
}

# From the network of worker, with the token an admin would type in and with another one.
scim_service_answers() {
  scim_status() {
    docker compose exec -T scim node -e \
      "fetch('http://scim:8080/scim/v2/Users', { headers: { Authorization: 'Bearer $1' } }).then((it) => console.log(it.status))"
  }
  [ "$(scim_status local-scim-token)" = "200" ] && [ "$(scim_status wrong)" = "401" ]
}

wait_for_routes

check "http redirects to https" http_redirects
check "mail.$IDP_DOMAIN" expect_status mail.$IDP_DOMAIN / 200
check "dashboard.$IDP_DOMAIN" expect_status dashboard.$IDP_DOMAIN / 200
check "sp.$IDP_DOMAIN" expect_status sp.$IDP_DOMAIN /simplesaml/module.php/core/welcome 200
check "expenses.$IDP_DOMAIN" expect_status expenses.$IDP_DOMAIN / 200
check "time-clock.$IDP_DOMAIN" expect_status time-clock.$IDP_DOMAIN / 200
check "acme.$IDP_DOMAIN reaches app" reaches_spring acme.$IDP_DOMAIN
check "globex.$IDP_DOMAIN reaches app" reaches_spring globex.$IDP_DOMAIN
check "unknown tenant refused" unknown_tenant_refused
check "ops.$IDP_DOMAIN reaches ops" reaches_spring ops.$IDP_DOMAIN
check "ops serves its pages with their policy" ops_pages_have_policy
check "unknown path stays on Traefik" expect_status acme.$IDP_DOMAIN /nothing 404
check "login page with its policy" login_page_has_policy
check "deep link of the login falls back to the page" expect_status acme.$IDP_DOMAIN /login/any/path 200
check "static files not listed" expect_status acme.$IDP_DOMAIN /login/assets/ 404
check "invitation link opens the login" expect_status acme.$IDP_DOMAIN /invite 200
check "reset link opens the login" expect_status acme.$IDP_DOMAIN /reset-password 200
check "link of a new device opens the login" expect_status acme.$IDP_DOMAIN /add-device 200
check "confirmation link opens the login" expect_status acme.$IDP_DOMAIN /confirm-email 200
check "/ leads to the console" root_leads_to_console
check "nginx serves the routes of spa-routes.json" spa_routes_on_nginx
check "platform schema migrated" platform_migrated
check "runtime role connects" runtime_role_connects
check "the SCIM service answers to its token alone" scim_service_answers
check "valkey" docker compose exec -T valkey valkey-cli ping
check "openbao transit round trip" transit_roundtrip
check "ops token cannot decrypt" ops_encrypts_only
check "signing keys of the IdP are published" signing_keys_published
check "app health" health app
check "worker health" health worker
check "ops health" health ops
check "no shell in the image of the services" no_shell

if lgtm_running; then
  check "grafana.$IDP_DOMAIN reaches Grafana" grafana_health
  check "app traces reach Tempo" traces_reach_tempo app
  check "worker traces reach Tempo" traces_reach_tempo worker
  check "ops traces reach Tempo" traces_reach_tempo ops
  check "app logs reach Loki" logs_reach_loki app
  check "worker logs reach Loki" logs_reach_loki worker
  check "ops logs reach Loki" logs_reach_loki ops
  check "app request latency reaches Prometheus" requests_reach_prometheus app
  check "ops request latency reaches Prometheus" requests_reach_prometheus ops
fi

exit "$failed"
