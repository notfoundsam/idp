-- Runs after Flyway creates its history table, so the tenant role never gets access to it.
ALTER DEFAULT PRIVILEGES IN SCHEMA ${flyway:defaultSchema}
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ${flyway:defaultSchema};
ALTER DEFAULT PRIVILEGES IN SCHEMA ${flyway:defaultSchema}
    GRANT USAGE, SELECT ON SEQUENCES TO ${flyway:defaultSchema};

CREATE TABLE tenant_keys (
    version     integer PRIMARY KEY,
    wrapped_key bytea       NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE user_keys (
    user_id    uuid PRIMARY KEY,
    keyset     bytea       NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE processed_events (
    event_id     uuid        NOT NULL,
    handler      text        NOT NULL,
    processed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (event_id, handler)
);

CREATE TABLE audit_entries (
    id                 uuid PRIMARY KEY,
    occurred_at        timestamptz NOT NULL,
    action             text        NOT NULL,
    actor_type         text        NOT NULL CHECK (actor_type IN ('USER', 'PRODUCT', 'DIRECTORY', 'SYSTEM', 'ANONYMOUS')),
    actor_id           uuid,
    target_type        text,
    target_id          uuid,
    -- What the page of a refused or failed login showed the user. Random, so it stays in the clear to be searched by.
    reference          text,
    ip_ciphertext      bytea,
    details_ciphertext bytea,
    CHECK ((actor_type IN ('USER', 'PRODUCT', 'DIRECTORY')) = (actor_id IS NOT NULL)),
    CHECK ((target_type IS NULL) = (target_id IS NULL))
);

CREATE INDEX audit_entries_journal ON audit_entries (occurred_at DESC, id DESC);
-- The card of a user reads the newest records about them.
CREATE INDEX audit_entries_target ON audit_entries (target_type, target_id, occurred_at DESC, id DESC);

-- The audit log narrowed to one person reads what they did next to what was done to them.
CREATE INDEX audit_entries_actor ON audit_entries (actor_id, occurred_at DESC, id DESC) WHERE actor_id IS NOT NULL;
CREATE INDEX audit_entries_action ON audit_entries (action, occurred_at DESC, id DESC);
CREATE INDEX audit_entries_reference ON audit_entries (reference) WHERE reference IS NOT NULL;

-- The default privileges of the baseline give every new table full DML, and this one is append-only.
REVOKE UPDATE, DELETE, TRUNCATE ON audit_entries FROM ${flyway:defaultSchema};

-- invited_at is the last time an invitation was asked for, and stays outside version: asking again changes nothing about the user.
-- accepted tells where a blocked user returns to. directory_state is what the directory of the customer said last, null for a user no
-- directory manages, and RELEASED once it deleted the user. blocked_by_directory tells its block from one by an admin.
-- directory_login is the login the directory calls the user by, null until it names one.
-- A user signs in with an email, a username or both, and an admin always has an email.
CREATE TABLE users (
    id               uuid PRIMARY KEY,
    email_index      bytea UNIQUE,
    email_ciphertext bytea,
    username_index      bytea UNIQUE,
    username_ciphertext bytea,
    -- The account began without an email. Only such an email may an admin take away.
    email_added      boolean     NOT NULL DEFAULT false,
    role             text        NOT NULL CHECK (role IN ('TENANT_ADMIN', 'USER')),
    status           text        NOT NULL CHECK (status IN ('INVITED', 'ACTIVE', 'BLOCKED')),
    invited_at       timestamptz NOT NULL DEFAULT now(),
    accepted         boolean     NOT NULL DEFAULT false,
    directory_state  text CHECK (directory_state IN ('ACTIVE', 'INACTIVE', 'RELEASED')),
    directory_login  text CHECK (directory_login IN ('EMAIL', 'USERNAME')),
    blocked_by_directory   boolean NOT NULL DEFAULT false,
    external_id_index      bytea UNIQUE,
    external_id_ciphertext bytea,
    version          bigint      NOT NULL DEFAULT 0,
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT users_email_whole CHECK ((email_index IS NULL) = (email_ciphertext IS NULL)),
    CONSTRAINT users_added_email CHECK (NOT email_added OR email_index IS NOT NULL),
    CONSTRAINT users_username_whole CHECK ((username_index IS NULL) = (username_ciphertext IS NULL)),
    CONSTRAINT users_has_login CHECK (email_index IS NOT NULL OR username_index IS NOT NULL),
    CONSTRAINT users_admin_has_email CHECK (role <> 'TENANT_ADMIN' OR email_index IS NOT NULL),
    CONSTRAINT users_directory_login_managed CHECK (directory_login IS NULL OR coalesce(directory_state IN ('ACTIVE', 'INACTIVE'), false)),
    CONSTRAINT users_directory_login_held CHECK (
        (directory_login IS DISTINCT FROM 'EMAIL' OR email_index IS NOT NULL)
        AND (directory_login IS DISTINCT FROM 'USERNAME' OR username_index IS NOT NULL)
    )
);

CREATE INDEX users_directory ON users (created_at, id) WHERE directory_state IS NOT NULL;

CREATE INDEX users_active_admins ON users (id) WHERE role = 'TENANT_ADMIN' AND status = 'ACTIVE';

-- Deferred: the email is encrypted with the user's key, so the key row comes before the user row.
ALTER TABLE user_keys
    ADD CONSTRAINT user_keys_user_id_fkey FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE user_profiles (
    user_id           uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    name_ciphertext   bytea,
    phone_ciphertext  bytea,
    version           bigint NOT NULL DEFAULT 0
);

-- Members and services hang on the id, so a renamed group keeps both. version counts changes of the name and description alone.
-- external_id is what the directory that manages the group knows it by.
CREATE TABLE groups (
    id          uuid PRIMARY KEY,
    name        text        NOT NULL,
    description text,
    external_id text,
    directory_managed boolean NOT NULL DEFAULT false,
    version     bigint      NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL
);

CREATE UNIQUE INDEX groups_name ON groups (lower(name));

CREATE TABLE group_members (
    group_id uuid        NOT NULL REFERENCES groups (id) ON DELETE CASCADE,
    user_id  uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    added_at timestamptz NOT NULL,
    PRIMARY KEY (group_id, user_id)
);

CREATE INDEX group_members_user_id ON group_members (user_id);

-- What the directory of the customer calls the SCIM API with. A revoked row stays, so the journal can name who acted.
CREATE TABLE directory_tokens (
    id           uuid PRIMARY KEY,
    name         text        NOT NULL,
    token_hash   bytea       NOT NULL UNIQUE,
    created_at   timestamptz NOT NULL,
    expires_at   timestamptz NOT NULL,
    last_used_at timestamptz,
    warned_at    timestamptz,
    revoked_at   timestamptz
);

-- A file of users an admin brings in. The file goes when the import ends, the row 30 days later.
CREATE TABLE user_imports (
    id                 uuid PRIMARY KEY,
    status             text        NOT NULL
        CHECK (status IN ('CHECKING', 'READY', 'APPLYING', 'DONE', 'REFUSED', 'CANCELLED')),
    reason             text,
    started_by         uuid,
    created_at         timestamptz NOT NULL,
    -- When an open import is given up, and when a closed one is deleted.
    expires_at         timestamptz NOT NULL,
    content_ciphertext bytea,
    report_ciphertext  bytea,
    version            bigint      NOT NULL DEFAULT 0,
    CHECK (status IN ('CHECKING', 'READY', 'APPLYING') = (content_ciphertext IS NOT NULL))
);

CREATE UNIQUE INDEX user_imports_one_open ON user_imports ((true)) WHERE status IN ('CHECKING', 'READY', 'APPLYING');

-- One row per user: a new invitation replaces the old one, and accepting deletes it.
CREATE TABLE invitations (
    user_id    uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    token_hash bytea       NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL
);

-- failed_attempts and next_attempt_at stay outside version: a failed attempt must not conflict with a change of the password.
CREATE TABLE password_credentials (
    user_id         uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    hash            text    NOT NULL,
    failed_attempts integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz,
    version         bigint  NOT NULL DEFAULT 0
);

-- last_used_step, failed_attempts and next_attempt_at stay outside version: they change on every login.
CREATE TABLE totp_credentials (
    user_id           uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    secret_ciphertext bytea   NOT NULL,
    confirmed_at      timestamptz,
    last_used_step    bigint,
    failed_attempts   integer NOT NULL DEFAULT 0,
    next_attempt_at   timestamptz,
    version           bigint  NOT NULL DEFAULT 0
);

CREATE TABLE recovery_codes (
    user_id   uuid  NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash bytea NOT NULL,
    PRIMARY KEY (user_id, code_hash)
);

-- No version: nothing here changes by a user's decision, and sign_count, backed_up and last_used_at change on every login.
CREATE TABLE passkey_credentials (
    id                       uuid PRIMARY KEY,
    user_id                  uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    credential_id            bytea       NOT NULL UNIQUE,
    attested_credential_data bytea       NOT NULL,
    sign_count               bigint      NOT NULL,
    backup_eligible          boolean     NOT NULL,
    backed_up                boolean     NOT NULL,
    created_at               timestamptz NOT NULL,
    last_used_at             timestamptz
);

CREATE INDEX passkey_credentials_user_id ON passkey_credentials (user_id);

-- A row with a user is a registration, a row with a flow a login: the login starts before anyone is known, and its response passes
-- in the flow that asked for it only. Flows belong to another context, so there is no foreign key.
CREATE TABLE passkey_challenges (
    challenge  bytea PRIMARY KEY,
    user_id    uuid REFERENCES users (id) ON DELETE CASCADE,
    expires_at timestamptz NOT NULL,
    flow_id    uuid,
    CONSTRAINT passkey_challenges_one_owner CHECK ((user_id IS NULL) <> (flow_id IS NULL))
);

CREATE INDEX passkey_challenges_expires_at ON passkey_challenges (expires_at);

-- One row per user: a new code replaces the old one. The token travels in a QR code, the code is typed next to the login.
CREATE TABLE device_codes (
    user_id    uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    token_hash bytea       NOT NULL UNIQUE,
    code_hash  bytea       NOT NULL,
    expires_at timestamptz NOT NULL
);

-- One row, inserted here, so a new tenant logs in under the defaults before anyone sets a policy. The bounds are the ones
-- TenantPolicy checks on every load: idle 5 to 60 minutes, absolute from idle up to 24 hours.
CREATE TABLE tenant_policies (
    id                       boolean PRIMARY KEY DEFAULT true CHECK (id),
    mfa_for_users            boolean NOT NULL DEFAULT true,
    passkey_required         boolean NOT NULL DEFAULT false,
    session_idle_seconds     bigint  NOT NULL DEFAULT 1800,
    session_absolute_seconds bigint  NOT NULL DEFAULT 43200,
    version                  bigint  NOT NULL DEFAULT 0,
    CONSTRAINT session_idle_in_bounds CHECK (session_idle_seconds BETWEEN 300 AND 3600),
    CONSTRAINT session_absolute_in_bounds CHECK (session_absolute_seconds BETWEEN session_idle_seconds AND 86400)
);

INSERT INTO tenant_policies DEFAULT VALUES;

-- last_seen_at stays outside version: it changes on requests, not by a decision.
-- device_hash is the device token of the browser at login, so a session that is kept keeps the trust of its browser.
CREATE TABLE sso_sessions (
    id                    uuid PRIMARY KEY,
    user_id               uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash            bytea       NOT NULL UNIQUE,
    factors               text[]      NOT NULL,
    ip_ciphertext         bytea,
    user_agent_ciphertext bytea,
    authenticated_at      timestamptz NOT NULL,
    last_seen_at          timestamptz NOT NULL,
    revoked_at            timestamptz,
    version               bigint      NOT NULL DEFAULT 0,
    device_hash           bytea
);

CREATE INDEX sso_sessions_user_id ON sso_sessions (user_id);

-- One token per browser, so several users of one browser hold one row each under the same token_hash.
CREATE TABLE trusted_devices (
    id                       uuid PRIMARY KEY,
    token_hash               bytea       NOT NULL,
    user_id                  uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at               timestamptz NOT NULL,
    last_login_at            timestamptz NOT NULL,
    expires_at               timestamptz NOT NULL,
    password_failed_attempts integer     NOT NULL DEFAULT 0,
    password_next_attempt_at timestamptz,
    totp_failed_attempts     integer     NOT NULL DEFAULT 0,
    totp_next_attempt_at     timestamptz,
    UNIQUE (token_hash, user_id)
);

CREATE INDEX trusted_devices_user ON trusted_devices (user_id, last_login_at);
CREATE INDEX trusted_devices_expires ON trusted_devices (expires_at);

-- A login that matched nobody leaves user_id empty, login_ciphertext is what tells it from a flow still waiting for one.
-- session_id has no foreign key: a session that is gone must refuse the flow built on it, not quietly detach from it.
-- enrolled holds the factors enrolled in the flow itself: they count for the login, never for trusting its browser (ADR-015).
-- step_lease_until is outside version: it only tells a parallel step to give up early, version keeps the flow correct on its own.
CREATE TABLE flows (
    id                 uuid PRIMARY KEY,
    user_id            uuid REFERENCES users (id) ON DELETE CASCADE,
    login_ciphertext   bytea,
    proved             text[]      NOT NULL,
    enrolled           text[]      NOT NULL DEFAULT '{}',
    required_assurance text        NOT NULL CHECK (required_assurance IN ('SINGLE_FACTOR', 'MULTI_FACTOR', 'PASSKEY')),
    fresh_login        boolean     NOT NULL,
    return_url         text,
    session_id         uuid,
    expires_at         timestamptz NOT NULL,
    version            bigint      NOT NULL DEFAULT 0,
    browser_hash       bytea       NOT NULL,
    step_lease_until   timestamptz
);

CREATE INDEX flows_user_id ON flows (user_id);
CREATE INDEX flows_expires_at ON flows (expires_at);

-- One row per user: a new request replaces the old one, and using it deletes it.
CREATE TABLE password_resets (
    user_id    uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    token_hash bytea       NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL
);

CREATE INDEX password_resets_expires_at ON password_resets (expires_at);

-- token_hash stays empty until the mail handler issues the token, which then exists only in the mail.
CREATE TABLE email_changes (
    user_id              uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    new_email_ciphertext bytea       NOT NULL,
    token_hash           bytea UNIQUE,
    expires_at           timestamptz NOT NULL
);

CREATE INDEX email_changes_expires_at ON email_changes (expires_at);

-- The old address has to outlive the change for as long as it takes to tell its owner. The handler deletes the row after the mail.
CREATE TABLE email_change_notices (
    user_id              uuid PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    old_email_ciphertext bytea       NOT NULL,
    expires_at           timestamptz NOT NULL
);

CREATE INDEX email_change_notices_expires_at ON email_change_notices (expires_at);

-- What changed in how a user signs in while no mail reached them, so a later login shows it. Gone once the user confirms it.
CREATE TABLE user_notices (
    id          uuid PRIMARY KEY,
    user_id     uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    kind        text        NOT NULL CHECK (kind IN ('PASSKEY_ADDED', 'TOTP_ADDED', 'PASSWORD_RESET', 'MFA_RESET', 'EMAIL_ADDED')),
    occurred_at timestamptz NOT NULL
);

CREATE INDEX user_notices_user_id ON user_notices (user_id);
CREATE INDEX user_notices_occurred_at ON user_notices (occurred_at);

-- One row: the EntityID is fixed at provisioning, so a later change of domains does not break the trust of every SP.
CREATE TABLE saml_identity (
    singleton  boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    entity_id  text NOT NULL,
    host       text NOT NULL
);

-- ACTIVE signs. NEXT is published in metadata first, so SPs learn it before it signs.
CREATE TABLE saml_signing_keys (
    id                     uuid PRIMARY KEY,
    status                 text        NOT NULL UNIQUE CHECK (status IN ('ACTIVE', 'NEXT')),
    certificate            bytea       NOT NULL,
    private_key_ciphertext bytea       NOT NULL,
    created_at             timestamptz NOT NULL
);

-- Nothing is released until an admin names it for the SP.
CREATE TABLE service_providers (
    id                     uuid PRIMARY KEY,
    entity_id              text    NOT NULL UNIQUE,
    name                   text    NOT NULL,
    signing_certificates   bytea[] NOT NULL,
    authn_requests_signed  boolean NOT NULL,
    name_id_format         text    NOT NULL CHECK (name_id_format IN ('EMAIL', 'PERSISTENT')),
    signed_part            text    NOT NULL CHECK (signed_part IN ('ASSERTION', 'RESPONSE', 'BOTH')),
    signature_algorithm    text    NOT NULL CHECK (signature_algorithm IN ('RSA_PSS_SHA256', 'RSA_SHA256')),
    version                bigint  NOT NULL DEFAULT 0,
    created_at             timestamptz NOT NULL,
    released_attributes    text[]  NOT NULL DEFAULT '{}',
    -- The product of `platform.catalog_products` it belongs to, null for one the tenant connected itself. `worker` alone changes it.
    product_id             uuid UNIQUE,
    enabled                boolean NOT NULL DEFAULT true
);

CREATE TABLE sp_acs_endpoints (
    sp_id      uuid    NOT NULL REFERENCES service_providers (id) ON DELETE CASCADE,
    acs_index  integer NOT NULL,
    url        text    NOT NULL,
    is_default boolean NOT NULL,
    PRIMARY KEY (sp_id, acs_index)
);

-- No version: an assignment is there or not, and a row per pair keeps two admins from conflicting over one SP.
CREATE TABLE sp_assignments (
    sp_id       uuid        NOT NULL REFERENCES service_providers (id) ON DELETE CASCADE,
    user_id     uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    assigned_at timestamptz NOT NULL,
    PRIMARY KEY (sp_id, user_id)
);

CREATE INDEX sp_assignments_user_id ON sp_assignments (user_id);

-- Every member of the group gets in, beside the users assigned directly.
CREATE TABLE sp_group_assignments (
    sp_id       uuid        NOT NULL REFERENCES service_providers (id) ON DELETE CASCADE,
    group_id    uuid        NOT NULL REFERENCES groups (id) ON DELETE CASCADE,
    assigned_at timestamptz NOT NULL,
    PRIMARY KEY (sp_id, group_id)
);

CREATE INDEX sp_group_assignments_group_id ON sp_group_assignments (group_id);

-- An accepted AuthnRequest waits here for the login it started. browser_hash stays empty until the browser comes back to its own
-- origin, because a cross-site arrival carries none of the cookies that bind a flow. ForceAuthn needs a login after accepted_at.
CREATE TABLE saml_requests (
    id                     uuid PRIMARY KEY,
    sp_id                  uuid        NOT NULL REFERENCES service_providers (id) ON DELETE CASCADE,
    acs_url                text        NOT NULL,
    request_ciphertext     bytea       NOT NULL,
    relay_state_ciphertext bytea,
    browser_hash           bytea,
    expires_at             timestamptz NOT NULL,
    accepted_at            timestamptz NOT NULL
);

CREATE INDEX saml_requests_expires_at ON saml_requests (expires_at);

-- A request ID is kept as a hash for as long as its IssueInstant would still be accepted, so a replay inside that window is refused.
CREATE TABLE saml_request_ids (
    sp_id      uuid        NOT NULL REFERENCES service_providers (id) ON DELETE CASCADE,
    id_hash    bytea       NOT NULL,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (sp_id, id_hash)
);

CREATE INDEX saml_request_ids_expires_at ON saml_request_ids (expires_at);

-- A persistent NameID: random, one per user and SP, so two SPs cannot join what they know of a user. It follows the user, not the
-- email, so a changed address keeps it and a new user under an old address gets another.
CREATE TABLE subject_identifiers (
    sp_id      uuid        NOT NULL REFERENCES service_providers (id) ON DELETE CASCADE,
    user_id    uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    value      text        NOT NULL,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (sp_id, user_id),
    UNIQUE (sp_id, value)
);

CREATE INDEX subject_identifiers_user_id ON subject_identifiers (user_id);

-- The accounts of users the IdP keeps in a service over SCIM. A product has no token here, since the IdP signs one for each turn, and its
-- url is the one of the catalog that the accounts are at. checked_at is null until this address answered. Of the sync, one event is on
-- its way while queued, turn is the number it has to carry, and dirty tells it that something changed since it began. warned_at is when
-- the admins heard of the problem. erring_since is when it began to answer single accounts with an error of its own while no call worked,
-- which is no problem of the service here and one of a product for its operators. version moves with the admin.
CREATE TABLE scim_connections (
    sp_id            uuid PRIMARY KEY REFERENCES service_providers (id) ON DELETE CASCADE,
    url              text,
    token_ciphertext bytea,
    enabled          boolean     NOT NULL,
    patches          boolean     NOT NULL,
    checked_at       timestamptz,
    problem          text,
    problem_since    timestamptz,
    warned_at        timestamptz,
    erring_since     timestamptz,
    failures         integer     NOT NULL,
    synced_at        timestamptz,
    queued           boolean     NOT NULL,
    dirty            boolean     NOT NULL,
    turn             bigint      NOT NULL,
    version          bigint      NOT NULL DEFAULT 0,
    CHECK (token_ciphertext IS NULL OR url IS NOT NULL)
);

-- No foreign key to users: the row outlives an erased user until the service deleted the account, and erased_at limits how long. The ID
-- is null for an account the service would not create. revision is the one of the user the last call was about, and problem is what
-- became of its step.
CREATE TABLE scim_accounts (
    sp_id                uuid    NOT NULL REFERENCES scim_connections (sp_id) ON DELETE CASCADE,
    user_id              uuid    NOT NULL,
    remote_id_ciphertext bytea,
    active               boolean NOT NULL,
    revision             bigint  NOT NULL,
    problem              text,
    problem_step         text,
    erased_at            timestamptz,
    PRIMARY KEY (sp_id, user_id),
    CHECK ((problem IS NULL) = (problem_step IS NULL))
);

CREATE INDEX scim_accounts_erased_at ON scim_accounts (erased_at) WHERE erased_at IS NOT NULL;
