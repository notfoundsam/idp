-- A rejected or cancelled request reaches no `worker` step, so `ops` erases its contact with the decision. It still cannot read it,
-- and the trigger keeps every role to erasing: a contact never changes after the submit, so approvers see what takes effect.
GRANT UPDATE (contact_ciphertext, contact_domain) ON tenant_requests TO ops_runtime;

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
