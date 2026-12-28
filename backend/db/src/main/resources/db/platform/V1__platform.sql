REVOKE ALL ON SCHEMA public FROM PUBLIC;

-- Roles belong to the cluster, so they outlive a recreated database.
DO $$
DECLARE
    runtime text;
BEGIN
    FOREACH runtime IN ARRAY ARRAY['app_runtime', 'worker_runtime', 'ops_runtime'] LOOP
        IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = runtime) THEN
            EXECUTE format('CREATE ROLE %I LOGIN NOINHERIT', runtime);
        END IF;
    END LOOP;
END
$$;

-- In AWS the services log in with tokens of IAM, which RDS takes from the members of this role alone. A plain Postgres has none.
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'rds_iam') THEN
        GRANT rds_iam TO app_runtime, worker_runtime, ops_runtime;
    END IF;
END
$$;

-- On the roles, so they hold whatever a client sets. `idp_owner` and `provisioner` stay unlimited for migrations and the DDL of
-- provisioning.
ALTER ROLE app_runtime SET statement_timeout = '5s';
ALTER ROLE app_runtime SET idle_in_transaction_session_timeout = '10s';
ALTER ROLE ops_runtime SET statement_timeout = '10s';
ALTER ROLE ops_runtime SET idle_in_transaction_session_timeout = '30s';
ALTER ROLE worker_runtime SET statement_timeout = '60s';
ALTER ROLE worker_runtime SET idle_in_transaction_session_timeout = '60s';

GRANT USAGE ON SCHEMA platform TO app_runtime, worker_runtime, ops_runtime;

-- A KEK replaced by a move still opens the backups taken before it, so `worker` destroys it only after they expire.
-- No destruction time means the tenant key is not yet wrapped by the new KEK.
-- Plans, features and limits are defined in code, so their names carry no CHECK: a new one needs no migration, and a release that
-- does not know a name ignores it.
CREATE TABLE tenants (
    id                         uuid PRIMARY KEY,
    name                       text        NOT NULL,
    status                     text        NOT NULL CHECK (status IN (
        'REQUESTED', 'APPROVED', 'PROVISIONING', 'ACTIVE', 'SUSPENDED', 'OFFBOARDING', 'DELETED'
    )),
    version                    bigint      NOT NULL DEFAULT 0,
    provisioning_step          text,
    kek_uri                    text,
    offboarding_after          timestamptz,
    created_at                 timestamptz NOT NULL DEFAULT now(),
    previous_kek_uri           text,
    previous_kek_destroy_after timestamptz,
    plan                       text        NOT NULL DEFAULT 'FREE',
    CHECK (previous_kek_destroy_after IS NULL OR previous_kek_uri IS NOT NULL)
);

CREATE TABLE tenant_domains (
    domain    text PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES tenants (id)
);

CREATE INDEX tenant_domains_tenant_id ON tenant_domains (tenant_id);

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

GRANT SELECT ON tenants, tenant_domains, tenant_feature_grants, tenant_limit_overrides TO app_runtime;
GRANT SELECT, UPDATE ON tenants TO worker_runtime;
GRANT SELECT ON tenant_domains, tenant_feature_grants, tenant_limit_overrides TO worker_runtime;
GRANT SELECT, INSERT, UPDATE ON tenants, tenant_domains TO ops_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_feature_grants, tenant_limit_overrides TO ops_runtime;

CREATE TABLE outbox (
    id                uuid PRIMARY KEY,
    tenant_id         uuid,
    aggregate_type    text        NOT NULL,
    aggregate_id      uuid        NOT NULL,
    aggregate_version bigint      NOT NULL,
    event_type        text        NOT NULL,
    payload           jsonb       NOT NULL DEFAULT '{}',
    correlation_id    uuid        NOT NULL,
    causation_id      uuid,
    status            text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'DONE', 'DEAD')),
    attempts          integer     NOT NULL DEFAULT 0,
    available_at      timestamptz NOT NULL DEFAULT now(),
    created_at        timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX outbox_pending ON outbox (available_at) WHERE status = 'PENDING';

ALTER TABLE outbox ENABLE ROW LEVEL SECURITY;

-- One policy for every tenant role: a tenant role name is derived from the tenant id, see TenantSchema.
CREATE POLICY outbox_tenant_insert ON outbox FOR INSERT TO PUBLIC
    WITH CHECK ('tenant_' || replace(tenant_id::text, '-', '') = current_user::text);

CREATE POLICY outbox_worker ON outbox FOR ALL TO worker_runtime
    USING (true)
    WITH CHECK (true);

CREATE POLICY outbox_ops_insert ON outbox FOR INSERT TO ops_runtime
    WITH CHECK (true);

GRANT SELECT, INSERT, UPDATE, DELETE ON outbox TO worker_runtime;
GRANT INSERT ON outbox TO ops_runtime;

CREATE TABLE operator_audit (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    actor       text        NOT NULL,
    action      text        NOT NULL,
    tenant_id   uuid,
    details     jsonb       NOT NULL DEFAULT '{}',
    occurred_at timestamptz NOT NULL DEFAULT now()
);

GRANT SELECT, INSERT ON operator_audit TO ops_runtime;
-- `worker` records the operator changes and the re-invites it applies.
GRANT INSERT ON operator_audit TO worker_runtime;

CREATE TABLE scheduled_locks (
    name         text PRIMARY KEY,
    locked_until timestamptz NOT NULL,
    holder       uuid        NOT NULL
);

GRANT SELECT, INSERT, UPDATE ON scheduled_locks TO worker_runtime;

-- A request changes a tenant only after approvals by operators other than its author. `ops` encrypts the contact of a request
-- and cannot read it back, because only `worker` holds the key to decrypt it: it reads the contact once and erases it. Column
-- grants hold this even for a query that asks for more. Each run of the CLI has a name of its own, which the author and the
-- journal keep. A request the CLI submitted is cancelled by any run of the CLI, so the request records that the CLI submitted it.
-- A re-invite reaches `SCHEDULED` with its last approval, and `worker` applies it at `effective_at` unless an operator vetoes it.
CREATE TABLE tenant_requests (
    id                 uuid PRIMARY KEY,
    kind               text        NOT NULL CHECK (kind IN ('CREATE', 'ENTITLEMENTS', 'REINVITE')),
    status             text        NOT NULL CHECK (status IN (
        'PENDING', 'SCHEDULED', 'APPROVED', 'REJECTED', 'CANCELLED', 'VETOED', 'FAILED'
    )),
    author             text        NOT NULL,
    tenant_id          uuid REFERENCES tenants (id),
    company_name       text,
    customer_ref       text,
    subdomain          text,
    plan               text,
    grants             text[],
    overrides          jsonb,
    products           uuid[],
    from_plan          text,
    from_grants        text[],
    from_overrides     jsonb,
    from_products      uuid[],
    contact_ciphertext bytea,
    contact_domain     text,
    decided_by         text,
    decided_at         timestamptz,
    reason             text,
    version            bigint      NOT NULL DEFAULT 0,
    created_at         timestamptz NOT NULL DEFAULT now(),
    via_cli            boolean     NOT NULL DEFAULT false,
    effective_at       timestamptz,
    vetoed_by          text,
    vetoed_at          timestamptz,
    veto_reason        text,
    failure            text,
    CONSTRAINT tenant_requests_create_fields
        CHECK (kind <> 'CREATE' OR (company_name IS NOT NULL AND subdomain IS NOT NULL AND plan IS NOT NULL)),
    CONSTRAINT tenant_requests_tenant CHECK (kind = 'CREATE' OR tenant_id IS NOT NULL),
    CONSTRAINT tenant_requests_entitlements_fields
        CHECK (kind <> 'ENTITLEMENTS' OR (plan IS NOT NULL AND from_plan IS NOT NULL)),
    CONSTRAINT tenant_requests_rejected_reason CHECK (status <> 'REJECTED' OR reason IS NOT NULL),
    CONSTRAINT tenant_requests_delayed_kind CHECK (status NOT IN ('SCHEDULED', 'VETOED', 'FAILED') OR kind = 'REINVITE'),
    CONSTRAINT tenant_requests_scheduled_effective_at CHECK (status <> 'SCHEDULED' OR effective_at IS NOT NULL),
    CONSTRAINT tenant_requests_vetoed_reason
        CHECK (status <> 'VETOED' OR (vetoed_by IS NOT NULL AND vetoed_at IS NOT NULL AND veto_reason IS NOT NULL)),
    CONSTRAINT tenant_requests_failed_failure CHECK (status <> 'FAILED' OR failure IS NOT NULL)
);

CREATE UNIQUE INDEX tenant_requests_pending_subdomain ON tenant_requests (subdomain)
    WHERE kind = 'CREATE' AND status = 'PENDING';
CREATE UNIQUE INDEX tenant_requests_pending_entitlements ON tenant_requests (tenant_id)
    WHERE kind = 'ENTITLEMENTS' AND status = 'PENDING';

-- A rejected, cancelled or vetoed request reaches no `worker` step, so `ops` erases its contact with the decision. It still cannot read it,
-- and the trigger keeps every role to erasing: a contact never changes after the submit, so approvers see what takes effect.
CREATE FUNCTION tenant_requests_contact_erased_only() RETURNS trigger LANGUAGE plpgsql AS
$$
BEGIN
    IF (NEW.contact_ciphertext IS NOT NULL AND NEW.contact_ciphertext IS DISTINCT FROM OLD.contact_ciphertext)
        OR (NEW.contact_domain IS NOT NULL AND NEW.contact_domain IS DISTINCT FROM OLD.contact_domain) THEN
        RAISE EXCEPTION 'The contact of tenant request % can only be erased', OLD.id;
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER tenant_requests_contact_erased_only
    BEFORE UPDATE OF contact_ciphertext, contact_domain ON tenant_requests
    FOR EACH ROW EXECUTE FUNCTION tenant_requests_contact_erased_only();

-- An approval made before its operator's sessions last ended is void, and that operator approves again in its place.
CREATE TABLE tenant_request_approvals (
    request_id  uuid        NOT NULL REFERENCES tenant_requests (id),
    operator    text        NOT NULL CHECK (operator = lower(operator)),
    approved_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (request_id, operator)
);

GRANT INSERT ON tenant_requests, tenant_request_approvals TO ops_runtime;
GRANT SELECT (
    id, kind, status, author, tenant_id, company_name, customer_ref, subdomain, plan, grants, overrides, products, from_plan,
    from_grants, from_overrides, from_products, contact_domain, decided_by, decided_at, reason, version, created_at, via_cli, effective_at, vetoed_by, vetoed_at,
    veto_reason, failure
) ON tenant_requests TO ops_runtime;
GRANT UPDATE (
    status, decided_by, decided_at, reason, tenant_id, version, contact_ciphertext, contact_domain, effective_at, vetoed_by, vetoed_at,
    veto_reason
) ON tenant_requests TO ops_runtime;
GRANT SELECT, UPDATE (approved_at) ON tenant_request_approvals TO ops_runtime;

-- `worker` applies a scheduled re-invite under the rules `ops` follows, and never decides a request.
GRANT SELECT (
    id, kind, status, author, tenant_id, company_name, customer_ref, subdomain, plan, grants, overrides, products, from_plan,
    from_grants, from_overrides, from_products, contact_ciphertext, contact_domain, decided_by, decided_at, reason, version, created_at, via_cli, effective_at,
    vetoed_by, vetoed_at, veto_reason, failure
) ON tenant_requests TO worker_runtime;
GRANT UPDATE (status, failure, version, contact_ciphertext, contact_domain) ON tenant_requests TO worker_runtime;
GRANT SELECT ON tenant_request_approvals TO worker_runtime;

-- `ops` owns its operators. An email or a display name names one operator at a time, and a removed operator frees both. Only an
-- approver approves, and only an approval made after `approver_since` counts, so one made before the flag was taken and given back
-- stays void.
CREATE TABLE operators (
    id                   uuid PRIMARY KEY,
    display_name         text        NOT NULL,
    email                text        NOT NULL,
    status               text        NOT NULL CHECK (status IN ('INVITED', 'ACTIVE', 'REMOVED')),
    invited_until        timestamptz,
    sessions_valid_after timestamptz NOT NULL DEFAULT now(),
    added_by             text        NOT NULL,
    added_via            text        NOT NULL CHECK (added_via IN ('BREAK_GLASS', 'REQUEST')),
    created_at           timestamptz NOT NULL DEFAULT now(),
    version              bigint      NOT NULL DEFAULT 0,
    approver             boolean     NOT NULL DEFAULT false,
    approver_since       timestamptz,
    CONSTRAINT operators_invited_until CHECK (status <> 'INVITED' OR invited_until IS NOT NULL),
    CONSTRAINT operators_approver_since CHECK (approver = (approver_since IS NOT NULL)),
    CONSTRAINT operators_removed_approver CHECK (status <> 'REMOVED' OR NOT approver)
);

CREATE UNIQUE INDEX operators_email ON operators (lower(email)) WHERE status <> 'REMOVED';
CREATE UNIQUE INDEX operators_display_name ON operators (lower(display_name)) WHERE status <> 'REMOVED';

CREATE TABLE operator_passkeys (
    id              uuid PRIMARY KEY,
    operator_id     uuid        NOT NULL REFERENCES operators (id),
    credential_id   bytea       NOT NULL UNIQUE,
    attested_data   bytea       NOT NULL,
    sign_count      bigint      NOT NULL,
    backup_eligible boolean     NOT NULL,
    backed_up       boolean     NOT NULL,
    label           text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    last_used_at    timestamptz
);

CREATE INDEX operator_passkeys_operator_id ON operator_passkeys (operator_id);

-- `worker` issues an enrolment and mails its token, `ops` spends it. Only the hash of a token is stored.
CREATE TABLE operator_enrolments (
    token_hash  bytea PRIMARY KEY,
    operator_id uuid        NOT NULL REFERENCES operators (id),
    expires_at  timestamptz NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX operator_enrolments_operator_id ON operator_enrolments (operator_id);

-- A change of who is an operator or an approver applies only after approvals by approvers other than its author and its target.
-- The last approval schedules it for `effective_at`, when `worker` applies it, or records why it failed. Until then any operator
-- but its target vetoes it. A scheduled change holds its target and its names as a pending one does.
CREATE TABLE operator_changes (
    id                 uuid PRIMARY KEY,
    kind               text        NOT NULL CHECK (kind IN ('ADD', 'REENROL', 'REMOVE', 'GRANT_APPROVER', 'REVOKE_APPROVER')),
    target_operator_id uuid REFERENCES operators (id),
    display_name       text,
    email              text,
    status             text        NOT NULL CHECK (status IN (
        'PENDING', 'SCHEDULED', 'APPROVED', 'REJECTED', 'CANCELLED', 'VETOED', 'FAILED'
    )),
    submitted_by       text        NOT NULL,
    decided_by         text,
    decided_at         timestamptz,
    reason             text,
    created_at         timestamptz NOT NULL DEFAULT now(),
    version            bigint      NOT NULL DEFAULT 0,
    effective_at       timestamptz,
    vetoed_by          text,
    vetoed_at          timestamptz,
    veto_reason        text,
    failure            text,
    CONSTRAINT operator_changes_add_fields
        CHECK (kind <> 'ADD' OR (display_name IS NOT NULL AND email IS NOT NULL AND target_operator_id IS NULL)),
    CONSTRAINT operator_changes_target CHECK (kind = 'ADD' OR target_operator_id IS NOT NULL),
    CONSTRAINT operator_changes_rejected_reason CHECK (status <> 'REJECTED' OR reason IS NOT NULL),
    CONSTRAINT operator_changes_scheduled_effective_at CHECK (status <> 'SCHEDULED' OR effective_at IS NOT NULL),
    CONSTRAINT operator_changes_vetoed_reason
        CHECK (status <> 'VETOED' OR (vetoed_by IS NOT NULL AND vetoed_at IS NOT NULL AND veto_reason IS NOT NULL)),
    CONSTRAINT operator_changes_failed_failure CHECK (status <> 'FAILED' OR failure IS NOT NULL)
);

CREATE UNIQUE INDEX operator_changes_pending_target ON operator_changes (target_operator_id)
    WHERE status IN ('PENDING', 'SCHEDULED') AND target_operator_id IS NOT NULL;
CREATE UNIQUE INDEX operator_changes_pending_email ON operator_changes (lower(email))
    WHERE kind = 'ADD' AND status IN ('PENDING', 'SCHEDULED');
CREATE UNIQUE INDEX operator_changes_pending_display_name ON operator_changes (lower(display_name))
    WHERE kind = 'ADD' AND status IN ('PENDING', 'SCHEDULED');
-- One new approver at a time, so the cap of approvers never has to weigh two grants against each other.
CREATE UNIQUE INDEX operator_changes_pending_grant ON operator_changes (kind)
    WHERE kind = 'GRANT_APPROVER' AND status IN ('PENDING', 'SCHEDULED');

CREATE TABLE operator_change_approvals (
    change_id   uuid        NOT NULL REFERENCES operator_changes (id),
    approved_by text        NOT NULL,
    approved_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (change_id, approved_by)
);

-- Who an operator is and how a change was asked for never change after the insert.
GRANT SELECT, INSERT ON operators, operator_changes, operator_change_approvals, operator_passkeys TO ops_runtime;
GRANT UPDATE (status, invited_until, sessions_valid_after, version, approver, approver_since) ON operators TO ops_runtime;
GRANT UPDATE (status, decided_by, decided_at, reason, version, effective_at, vetoed_by, vetoed_at, veto_reason)
    ON operator_changes TO ops_runtime;
GRANT UPDATE (approved_at) ON operator_change_approvals TO ops_runtime;
GRANT UPDATE (sign_count, backed_up, label, last_used_at), DELETE ON operator_passkeys TO ops_runtime;
GRANT SELECT, DELETE ON operator_enrolments TO ops_runtime;

-- `worker` issues enrolments and applies scheduled changes, under the rules `ops` follows. It never decides a change.
GRANT SELECT, INSERT ON operators TO worker_runtime;
GRANT UPDATE (status, invited_until, sessions_valid_after, version, approver, approver_since) ON operators TO worker_runtime;
GRANT SELECT, DELETE ON operator_passkeys TO worker_runtime;
GRANT SELECT, INSERT, DELETE ON operator_enrolments TO worker_runtime;
GRANT SELECT ON operator_changes, operator_change_approvals TO worker_runtime;
GRANT UPDATE (status, failure, version) ON operator_changes TO worker_runtime;

-- Our products, registered once for every tenant. An entity ID never changes, and `version` counts changes of the settings alone, so
-- stopping a product or revoking a key leaves a waiting correction standing.
CREATE TABLE catalog_products (
    id                    uuid PRIMARY KEY,
    name                  text        NOT NULL,
    entity_id             text        NOT NULL UNIQUE,
    acs_url               text        NOT NULL,
    signing_certificates  text[]      NOT NULL,
    authn_requests_signed boolean     NOT NULL,
    released_attributes   text[]      NOT NULL,
    signed_part           text        NOT NULL CHECK (signed_part IN ('ASSERTION', 'RESPONSE', 'BOTH')),
    signature_algorithm   text        NOT NULL CHECK (signature_algorithm IN ('RSA_PSS_SHA256', 'RSA_SHA256')),
    -- Where the product takes the accounts of its users from the IdP, null for one that does not.
    scim_url              text,
    suspended_at          timestamptz,
    -- When the operators last heard that it takes no accounts, null while it does. `worker` alone writes it.
    outage_told_at        timestamptz,
    version               bigint      NOT NULL DEFAULT 0,
    created_at            timestamptz NOT NULL
);

CREATE UNIQUE INDEX catalog_products_name ON catalog_products (lower(name));

-- Public keys alone. A key names one product, so a token never fits two.
CREATE TABLE catalog_product_keys (
    kid        text PRIMARY KEY,
    product_id uuid        NOT NULL REFERENCES catalog_products (id),
    public_key bytea       NOT NULL,
    added_at   timestamptz NOT NULL
);

CREATE INDEX catalog_product_keys_product ON catalog_product_keys (product_id);

CREATE TABLE catalog_changes (
    id           uuid PRIMARY KEY,
    kind         text        NOT NULL CHECK (kind IN ('REGISTER', 'UPDATE', 'ADD_KEY')),
    product_id   uuid REFERENCES catalog_products (id),
    entity_id    text,
    seen         jsonb,
    seen_version bigint,
    wanted       jsonb,
    public_key   bytea,
    resume       boolean     NOT NULL DEFAULT false,
    status       text        NOT NULL CHECK (status IN (
        'PENDING', 'SCHEDULED', 'APPROVED', 'REJECTED', 'CANCELLED', 'VETOED', 'FAILED'
    )),
    submitted_by text        NOT NULL,
    decided_by   text,
    decided_at   timestamptz,
    reason       text,
    created_at   timestamptz NOT NULL DEFAULT now(),
    version      bigint      NOT NULL DEFAULT 0,
    effective_at timestamptz,
    vetoed_by    text,
    vetoed_at    timestamptz,
    veto_reason  text,
    failure      text,
    CONSTRAINT catalog_changes_register_fields
        CHECK (kind <> 'REGISTER' OR (product_id IS NULL AND entity_id IS NOT NULL AND wanted IS NOT NULL)),
    CONSTRAINT catalog_changes_product CHECK (kind = 'REGISTER' OR product_id IS NOT NULL),
    CONSTRAINT catalog_changes_update_fields
        CHECK (kind <> 'UPDATE' OR (wanted IS NOT NULL AND seen IS NOT NULL AND seen_version IS NOT NULL)),
    CONSTRAINT catalog_changes_key CHECK (kind <> 'ADD_KEY' OR public_key IS NOT NULL),
    CONSTRAINT catalog_changes_resume CHECK (NOT resume OR kind = 'UPDATE'),
    CONSTRAINT catalog_changes_rejected_reason CHECK (status <> 'REJECTED' OR reason IS NOT NULL),
    CONSTRAINT catalog_changes_scheduled_effective_at CHECK (status <> 'SCHEDULED' OR effective_at IS NOT NULL),
    CONSTRAINT catalog_changes_vetoed_reason
        CHECK (status <> 'VETOED' OR (vetoed_by IS NOT NULL AND vetoed_at IS NOT NULL AND veto_reason IS NOT NULL)),
    CONSTRAINT catalog_changes_failed_failure CHECK (status <> 'FAILED' OR failure IS NOT NULL)
);

CREATE UNIQUE INDEX catalog_changes_waiting ON catalog_changes (product_id, kind)
    WHERE status IN ('PENDING', 'SCHEDULED') AND product_id IS NOT NULL;
CREATE UNIQUE INDEX catalog_changes_waiting_name ON catalog_changes (lower(wanted ->> 'name'))
    WHERE kind = 'REGISTER' AND status IN ('PENDING', 'SCHEDULED');
CREATE UNIQUE INDEX catalog_changes_waiting_entity_id ON catalog_changes (entity_id)
    WHERE kind = 'REGISTER' AND status IN ('PENDING', 'SCHEDULED');

CREATE TABLE catalog_change_approvals (
    change_id   uuid        NOT NULL REFERENCES catalog_changes (id),
    approved_by text        NOT NULL,
    approved_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (change_id, approved_by)
);

-- `ops` decides changes and stops a product or a key at once. It never writes the settings of a product or a key: a change does,
-- applied by `worker` after its delay.
GRANT SELECT ON catalog_products, catalog_product_keys TO ops_runtime;
GRANT UPDATE (suspended_at) ON catalog_products TO ops_runtime;
GRANT DELETE ON catalog_product_keys TO ops_runtime;
GRANT SELECT, INSERT ON catalog_changes, catalog_change_approvals TO ops_runtime;
GRANT UPDATE (status, decided_by, decided_at, reason, version, effective_at, vetoed_by, vetoed_at, veto_reason)
    ON catalog_changes TO ops_runtime;
GRANT UPDATE (approved_at) ON catalog_change_approvals TO ops_runtime;

GRANT SELECT, INSERT ON catalog_products, catalog_product_keys TO worker_runtime;
GRANT UPDATE (
    name, acs_url, signing_certificates, authn_requests_signed, released_attributes, signed_part, signature_algorithm, scim_url,
    suspended_at, outage_told_at, version
) ON catalog_products TO worker_runtime;
GRANT SELECT ON catalog_changes, catalog_change_approvals TO worker_runtime;
GRANT UPDATE (status, failure, version) ON catalog_changes TO worker_runtime;

GRANT SELECT ON catalog_products, catalog_product_keys TO app_runtime;

-- What a tenant holds beside its plan. An approved request adds and removes rows, and `worker` tells whether the Service Provider of
-- the product is there: `CONFLICT` while the tenant has one of its own under the same entity ID.
CREATE TABLE tenant_products (
    tenant_id  uuid NOT NULL REFERENCES tenants (id),
    product_id uuid NOT NULL REFERENCES catalog_products (id),
    state      text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'READY', 'CONFLICT')),
    PRIMARY KEY (tenant_id, product_id)
);

CREATE INDEX tenant_products_product ON tenant_products (product_id);

GRANT SELECT, INSERT, DELETE ON tenant_products TO ops_runtime;
GRANT SELECT, UPDATE (state) ON tenant_products TO worker_runtime;
GRANT SELECT ON tenant_products TO app_runtime;
