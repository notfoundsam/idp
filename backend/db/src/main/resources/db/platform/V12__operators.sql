-- `ops` owns its operators. An email or a display name names one operator at a time, and a removed operator frees both.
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
    CONSTRAINT operators_invited_until CHECK (status <> 'INVITED' OR invited_until IS NOT NULL)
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

-- A change of who is an operator applies only after approvals by operators other than its author and its target.
CREATE TABLE operator_changes (
    id                 uuid PRIMARY KEY,
    kind               text        NOT NULL CHECK (kind IN ('ADD', 'REENROL', 'REMOVE')),
    target_operator_id uuid REFERENCES operators (id),
    display_name       text,
    email              text,
    status             text        NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    submitted_by       text        NOT NULL,
    decided_by         text,
    decided_at         timestamptz,
    reason             text,
    created_at         timestamptz NOT NULL DEFAULT now(),
    version            bigint      NOT NULL DEFAULT 0,
    CONSTRAINT operator_changes_add_fields
        CHECK (kind <> 'ADD' OR (display_name IS NOT NULL AND email IS NOT NULL AND target_operator_id IS NULL)),
    CONSTRAINT operator_changes_target CHECK (kind = 'ADD' OR target_operator_id IS NOT NULL),
    CONSTRAINT operator_changes_rejected_reason CHECK (status <> 'REJECTED' OR reason IS NOT NULL)
);

CREATE UNIQUE INDEX operator_changes_pending_target ON operator_changes (target_operator_id)
    WHERE status = 'PENDING' AND target_operator_id IS NOT NULL;
CREATE UNIQUE INDEX operator_changes_pending_email ON operator_changes (lower(email))
    WHERE kind = 'ADD' AND status = 'PENDING';
CREATE UNIQUE INDEX operator_changes_pending_display_name ON operator_changes (lower(display_name))
    WHERE kind = 'ADD' AND status = 'PENDING';

CREATE TABLE operator_change_approvals (
    change_id   uuid        NOT NULL REFERENCES operator_changes (id),
    approved_by text        NOT NULL,
    approved_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (change_id, approved_by)
);

-- Who an operator is and how a change was asked for never change after the insert.
GRANT SELECT, INSERT ON operators, operator_changes, operator_change_approvals, operator_passkeys TO ops_runtime;
GRANT UPDATE (status, invited_until, sessions_valid_after, version) ON operators TO ops_runtime;
GRANT UPDATE (status, decided_by, decided_at, reason, version) ON operator_changes TO ops_runtime;
GRANT UPDATE (sign_count, backed_up, label, last_used_at), DELETE ON operator_passkeys TO ops_runtime;
GRANT SELECT, DELETE ON operator_enrolments TO ops_runtime;

GRANT SELECT ON operators TO worker_runtime;
GRANT INSERT, DELETE ON operator_enrolments TO worker_runtime;
