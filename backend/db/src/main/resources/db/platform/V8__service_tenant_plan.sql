-- Operators sign in through the service tenant, and no one can change its plan, so one bootstrapped before V7 gets the hub here.
UPDATE tenants SET plan = 'HUB'
WHERE id IN (SELECT tenant_id FROM tenant_applications WHERE requested_subdomain = 'ops-sso');
