#!/usr/bin/env python3
"""Asks the local Postgres, read only, in the schema of a tenant or in platform.

Each statement, SQL or a \\d command of psql, runs on its own. --write lets them change the data.
"""
import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SUBDOMAIN = re.compile(r"[a-z0-9][a-z0-9-]*")


def psql(statements, *, schema="platform", write=False, extra=()):
    settings = f"-c search_path={schema},platform -c default_transaction_read_only={'off' if write else 'on'}"
    command = ["docker", "compose", "exec", "-T", "-e", f"PGOPTIONS={settings}", "postgres"]
    command += ["psql", "-U", "postgres", "-d", "idp", "-X", "-v", "ON_ERROR_STOP=1", "-P", "pager=off", *extra]
    return [*command, *(part for statement in statements for part in ("-c", statement))]


def schema_of(subdomain, run=subprocess.run):
    if not SUBDOMAIN.fullmatch(subdomain):
        sys.exit("a tenant is named by its subdomain, such as acme")
    sql = f"select distinct tenant_id from platform.tenant_domains where split_part(domain, '.', 1) = '{subdomain}'"
    found = run(psql([sql], extra=("-tA",)), cwd=ROOT, capture_output=True, text=True, check=False)
    if found.returncode != 0:
        sys.exit(found.stderr.strip())
    ids = found.stdout.split()
    if len(ids) != 1:
        sys.exit(f"{len(ids)} tenants have the subdomain {subdomain}")
    return f"tenant_{ids[0].replace('-', '')}"


def main(arguments, run=subprocess.run):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--tenant", metavar="SUBDOMAIN")
    parser.add_argument("--write", action="store_true")
    parser.add_argument("statements", nargs="+")
    options = parser.parse_args(arguments)
    schema = schema_of(options.tenant, run) if options.tenant else "platform"
    return run(psql(options.statements, schema=schema, write=options.write), cwd=ROOT, check=False).returncode


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
