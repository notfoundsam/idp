-- Plans, features and limits are defined in code, so their names carry no CHECK: a new one needs no migration, and a release that
-- does not know a name ignores it.
ALTER TABLE tenants ADD COLUMN plan text NOT NULL DEFAULT 'FREE';

CREATE TABLE tenant_feature_grants (
    tenant_id  uuid        NOT NULL REFERENCES tenants (id),
    feature    text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, feature)
);

CREATE TABLE tenant_limit_overrides (
    tenant_id  uuid        NOT NULL REFERENCES tenants (id),
    limit_name text        NOT NULL,
    value      bigint      NOT NULL CHECK (value >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, limit_name)
);

GRANT SELECT ON tenant_feature_grants, tenant_limit_overrides TO app_runtime, worker_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_feature_grants, tenant_limit_overrides TO ops_runtime;
