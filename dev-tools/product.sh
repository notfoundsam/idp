#!/usr/bin/env bash
# Adds products to the local environment that behave like ours, see "Products" in dev-tools/README.md. All of them run on dev-tools/scim.
set -euo pipefail

cd "$(dirname "$0")/.."
[ ! -f .env ] || { set -a; source .env; set +a; }
source dev-tools/domains.sh

usage() {
  cat >&2 <<'TEXT'
usage: dev-tools/product.sh new <name> [--tenant <subdomain>]... [--users <n>] [--kind clock|expenses|notes]
                              [--accent <#rrggbb>] [--no-patch | --patch] [--slow <ms>]
       dev-tools/product.sh list
       dev-tools/product.sh reset <name>

new    registers the product, or changes the one of that name, and gives it to the tenants
       --users    so many people of its own at each tenant named, whom the IdP does not know yet
       --kind     what people do there: clock in and out, hand in expenses, or write notes, which is the default
       --accent   the colour of its pages
       --no-patch takes only whole accounts, --slow answers every call of the IdP that late
list   the products with their address, behaviour and users
reset  forgets the users and the history of a product, not its behaviour
TEXT
  exit 1
}

fail() {
  echo "$1" >&2
  exit 1
}

manage() {
  docker compose exec -T scim node /dev-tools/scim/manage.mjs "$@"
}

sql() {
  docker compose exec -T postgres psql -U postgres -d idp -tAc "$1"
}

new() {
  local name="${1:-}" users=0 host key id settings=() tenants=() ids=()
  [ -n "$name" ] && [[ "$name" != --* ]] || usage
  shift
  while [ $# -gt 0 ]; do
    case "$1" in
      --no-patch) settings+=('"patch":false'); shift; continue ;;
      --patch) settings+=('"patch":true'); shift; continue ;;
    esac
    [ $# -gt 1 ] || usage
    case "$1" in
      --tenant) [[ "$2" =~ ^[a-z0-9][a-z0-9-]*$ ]] || fail "a tenant is named by its subdomain, such as acme"; tenants+=("$2") ;;
      --users) [[ "$2" =~ ^[0-9]{1,4}$ ]] || fail "--users takes a number"; users="$2" ;;
      --kind) [[ "$2" =~ ^(clock|expenses|notes)$ ]] || fail "--kind is clock, expenses or notes"; settings+=("\"kind\":\"$2\"") ;;
      --accent) [[ "$2" =~ ^#[0-9a-fA-F]{6}$ ]] || fail "--accent takes a colour such as #17593a"; settings+=("\"accent\":\"$2\"") ;;
      --slow) [[ "$2" =~ ^[0-9]{1,5}$ ]] || fail "--slow takes milliseconds"; settings+=("\"delayMs\":$((10#$2))") ;;
      *) usage ;;
    esac
    shift 2
  done
  [ "$users" = 0 ] || [ ${#tenants[@]} -gt 0 ] || fail "--users needs a --tenant to put them in"

  host="$(manage host "$name")"
  [ -n "$host" ] || fail "the name needs a letter or a digit"
  [ -z "$(sql "select 1 from platform.tenant_domains where domain = '$host.$IDP_DOMAIN'")" ] || fail "a tenant lives at $host.$IDP_DOMAIN"
  if [ -z "$(sql "select 1 from platform.catalog_products where entity_id = 'https://$host.$IDP_DOMAIN/saml'")" ]; then
    for domain in "${DOMAINS[@]}"; do
      [ "$domain" != "$host.$IDP_DOMAIN" ] || fail "$domain is taken by the environment itself"
    done
  fi
  for tenant in ${tenants[@]+"${tenants[@]}"}; do
    id="$(sql "select tenant_id from platform.tenant_domains where domain = '$tenant.$IDP_DOMAIN'")"
    [ -n "$id" ] || fail "there is no tenant $tenant"
    ids+=("$id")
  done

  key="$(manage key "$name")"
  docker compose --progress quiet run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
    worker java -jar /app/service.jar local-product "$name" "$key" ${ids[@]+"${ids[@]}"}
  docker compose --progress quiet run --rm --no-deps product-ids

  local named=()
  for tenant in ${tenants[@]+"${tenants[@]}"}; do named+=("\"$tenant\""); done
  local IFS=,
  manage POST "/products/$host" "{\"settings\":{${settings[*]-}},\"tenants\":[${named[*]-}],\"users\":$((10#$users))}"
  getent hosts "$host.$IDP_DOMAIN" >/dev/null 2>&1 ||
    echo "This machine does not resolve it. Where /etc/hosts names the domains, add: 127.0.0.1 $host.$IDP_DOMAIN"
}

command="${1:-}"
[ $# -eq 0 ] || shift
case "$command" in
  new) new "$@" ;;
  list) manage GET /products ;;
  reset) [ $# -eq 1 ] || usage; manage DELETE "/products/$(manage host "$1")" ;;
  *) usage ;;
esac
