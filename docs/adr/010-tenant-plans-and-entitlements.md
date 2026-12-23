# ADR-010: Tenant plans and entitlements

## Status

Accepted

## Decision

- **Plans in code:** `Plan` in `idp.sharedkernel.tenant` names the features and limits of each plan. `FREE` has no feature and at most 100 users, `HUB` has every feature and no limit. A tenant stores only the name of its plan in `platform.tenants.plan`, and a new tenant starts on the plan, grants and overrides of its creation request. The service tenant `ops-sso` is `HUB` from its bootstrap, and its plan cannot change. Superseded: [ADR-013](013-operator-accounts.md) removes the service tenant, and a tenant left at `ops-sso` changes its plan like any other.
- **Grants and overrides in the database:** a row of `platform.tenant_feature_grants` adds one feature on top of the plan, a row of `platform.tenant_limit_overrides` replaces one limit, higher or lower. `Entitlements` is the plan with both. A name the running release does not know is ignored and logged, and an unknown plan counts as `FREE`.
- **Operator-driven, no expiry:** the plan, the grants and the overrides change only through an entitlement request that other operators approve, see [ADR-012](012-operator-requests-and-approvals.md), and only while the tenant is `ACTIVE` or `SUSPENDED`. Nothing expires and nothing is billed. Each approved request bumps the version of the tenant, is audited and publishes one `tenant.entitlements_changed`.
- **A downgrade weakens no control:** only actions that give access or relax the policy are paid. Taking access away, the admin role included, blocking, ending sessions, erasing, resetting the policy and rotating the signing key are free on every plan.
- **Effect within the cache TTL:** `TenantResolver` reads the entitlements with the tenant in the same cached lookup, so `app` applies a change within the TTL of its tenant cache, as it does a suspension. `worker` reads them when it needs them through `TenancyService.entitlements`.

## Rationale

Sales decide what a tenant gets, so a plan changes rarely and by hand, and an expiry date or a billing system would only add a way to lose access by accident. Plans in code are reviewed and tested with the features they gate, and a new plan or feature needs no migration. Grants and overrides sell one feature or raise one limit without a plan per customer. The names carry no `CHECK`, so a release can add one, and ignoring an unknown name keeps an older release serving after a rollback. A feature check in the request path must not cost a query per request, so the entitlements ride on the tenant cache, which already accepts a delay of one TTL for a suspension. Operators signed in through the service tenant and needed its users and assignments, so its plan was fixed, until [ADR-013](013-operator-accounts.md) gave operators accounts of their own. A customer who stops paying must still be able to protect its users, so no protective action sits behind a plan.
