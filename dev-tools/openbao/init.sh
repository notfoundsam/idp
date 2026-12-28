#!/bin/sh
# Runs on every `up`: a restarted server starts sealed, and dev mode would lose keys that Postgres still depends on.
set -eu

STATE=/openbao/file/local-init
TOKEN=local-dev-token
OPS_TOKEN=local-ops-token

# `bao status` exits with 2 while the server is sealed, which still means it is reachable.
attempts=0
until bao status >/dev/null 2>&1 || [ $? -eq 2 ]; do
  attempts=$((attempts + 1))
  if [ "$attempts" -gt 60 ]; then
    echo "OpenBao did not start" >&2
    exit 1
  fi
  sleep 0.5
done

if ! bao status -format=json | grep -q '"initialized": true'; then
  bao operator init -key-shares=1 -key-threshold=1 >"$STATE"
fi

bao operator unseal "$(sed -n 's/^Unseal Key 1: //p' "$STATE")" >/dev/null

BAO_TOKEN="$(sed -n 's/^Initial Root Token: //p' "$STATE")"
export BAO_TOKEN

# Raft needs a moment after unseal to elect a leader. Until then the server reads already and refuses to write, so only its health,
# which is 200 for an active node alone, tells when to go on.
attempts=0
until wget -q -O /dev/null "$BAO_ADDR/v1/sys/health" 2>/dev/null; do
  attempts=$((attempts + 1))
  if [ "$attempts" -gt 60 ]; then
    echo "OpenBao has no active node" >&2
    exit 1
  fi
  sleep 0.5
done

bao token lookup "$TOKEN" >/dev/null 2>&1 || bao token create -id="$TOKEN" -policy=root -orphan >/dev/null
bao secrets list | grep -q '^transit/' || bao secrets enable transit >/dev/null
# Terraform creates this KEK in production, because it belongs to no tenant.
bao write -f transit/keys/platform-contacts >/dev/null
bao write transit/keys/platform-contacts/config auto_rotate_period=8760h >/dev/null

# The key the IdP signs its calls to our products with, by Terraform in production too. Making it again changes nothing.
bao write -f transit/keys/platform-signing type=ecdsa-p256 >/dev/null

# `ops` stores contacts and never reads them, so its token stops at `Encrypt` as its IAM role does in production.
bao policy write ops - >/dev/null <<'RULES'
path "transit/keys/platform-contacts" { capabilities = ["read"] }
path "transit/encrypt/platform-contacts" { capabilities = ["update"] }
RULES
bao token lookup "$OPS_TOKEN" >/dev/null 2>&1 || bao token create -id="$OPS_TOKEN" -policy=ops -orphan >/dev/null
