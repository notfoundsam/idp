-- A request changes a tenant only after approvals by operators other than its author. `ops` encrypts the contact of a request
-- and cannot read it back, because only `worker` holds the key to decrypt it: it reads the contact once and erases it. Column
-- grants hold this even for a query that asks for more.
CREATE TABLE tenant_requests (
    id                 uuid PRIMARY KEY,
    kind               text        NOT NULL CHECK (kind IN ('CREATE', 'ENTITLEMENTS', 'REINVITE')),
    status             text        NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    author             text        NOT NULL,
    tenant_id          uuid REFERENCES tenants (id),
    company_name       text,
    customer_ref       text,
    subdomain          text,
    plan               text,
    grants             text[],
    overrides          jsonb,
    from_plan          text,
    from_grants        text[],
    from_overrides     jsonb,
    contact_ciphertext bytea,
    contact_domain     text,
    decided_by         text,
    decided_at         timestamptz,
    reason             text,
    version            bigint      NOT NULL DEFAULT 0,
    created_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT tenant_requests_create_fields
        CHECK (kind <> 'CREATE' OR (company_name IS NOT NULL AND subdomain IS NOT NULL AND plan IS NOT NULL)),
    CONSTRAINT tenant_requests_tenant CHECK (kind = 'CREATE' OR tenant_id IS NOT NULL),
    CONSTRAINT tenant_requests_entitlements_fields
        CHECK (kind <> 'ENTITLEMENTS' OR (plan IS NOT NULL AND from_plan IS NOT NULL)),
    CONSTRAINT tenant_requests_rejected_reason CHECK (status <> 'REJECTED' OR reason IS NOT NULL)
);

CREATE UNIQUE INDEX tenant_requests_pending_subdomain ON tenant_requests (subdomain)
    WHERE kind = 'CREATE' AND status = 'PENDING';
CREATE UNIQUE INDEX tenant_requests_pending_entitlements ON tenant_requests (tenant_id)
    WHERE kind = 'ENTITLEMENTS' AND status = 'PENDING';

CREATE TABLE tenant_request_approvals (
    request_id  uuid        NOT NULL REFERENCES tenant_requests (id),
    operator    text        NOT NULL CHECK (operator = lower(operator)),
    approved_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (request_id, operator)
);

GRANT INSERT ON tenant_requests, tenant_request_approvals TO ops_runtime;
GRANT SELECT (
    id, kind, status, author, tenant_id, company_name, customer_ref, subdomain, plan, grants, overrides, from_plan, from_grants,
    from_overrides, contact_domain, decided_by, decided_at, reason, version, created_at
) ON tenant_requests TO ops_runtime;
GRANT UPDATE (status, decided_by, decided_at, reason, tenant_id, version) ON tenant_requests TO ops_runtime;
GRANT SELECT ON tenant_request_approvals TO ops_runtime;

GRANT SELECT (id, kind, tenant_id, status, contact_ciphertext, contact_domain) ON tenant_requests TO worker_runtime;
GRANT UPDATE (contact_ciphertext, contact_domain) ON tenant_requests TO worker_runtime;
