#!/usr/bin/env bash
# Gives the local `ops` two operators to try it with, one who submits a request and one who approves it. Each address, the two below
# or the ones given, becomes an invited operator through the `local-operators` command of `worker`, which also puts an operator back to
# invited without passkeys, and `worker` mails each an enrolment link. The e2e tests use other addresses, so they leave these alone.
set -euo pipefail

cd "$(dirname "$0")/.."
source dev-tools/domains.sh
ca="${CAROOT:-$(mkcert -CAROOT)}/rootCA.pem"

if [ "$#" -eq 0 ]; then
  set -- first@ops.test second@ops.test
fi

# Older links of an address no longer work, so their mails go first.
for email in "$@"; do
  curl --fail --silent --show-error --max-time 10 --cacert "$ca" -o /dev/null -X DELETE \
    "https://mail.$IDP_DOMAIN/api/v1/search?query=to:%22$email%22"
done

docker compose run --rm --no-deps -e SPRING_MAIN_BANNER_MODE=off -e LOGGING_LEVEL_ROOT=WARN \
  worker java -jar /app/service.jar local-operators "$@"

echo "The enrolment links of $* are in Mailpit, https://mail.$IDP_DOMAIN, and open https://ops.$IDP_DOMAIN/enrol."
