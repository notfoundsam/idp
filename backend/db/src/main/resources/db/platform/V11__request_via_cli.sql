-- Each run of the CLI has a name of its own, which the author and the journal keep. A request the CLI submitted is cancelled by any
-- run of the CLI, so the request records that the CLI submitted it.
ALTER TABLE tenant_requests ADD COLUMN via_cli boolean NOT NULL DEFAULT false;

GRANT SELECT (via_cli) ON tenant_requests TO ops_runtime;
