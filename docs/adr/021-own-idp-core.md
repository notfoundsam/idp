# ADR-021: An own core instead of Keycloak

## Status

Accepted

## Decision

- **The core stays ours:** login, sessions, users and the SAML endpoints are code of this repository. The protocols come from libraries, OpenSAML ([ADR-004](004-saml-library-and-keys.md)) and webauthn4j.
- **Keycloak is not used:** neither as a whole nor as a core under our own console, approvals and catalog. It was compared in December 2026, at version 26.8 and before our first release.
- **Later protocols join as adapters:** neither OIDC for services nor a login through the identity provider of a customer is planned. Each would become an adapter around the one `AuthFlow`, as SAML is, on a library:
  - **OIDC for services:** the authorization server of Spring Security 7. It takes the issuer from the request, and its clients, authorizations, consents and keys sit behind interfaces, so they can live in the schema of the tenant. `app` has no Spring Security today and would get it for these paths alone.
  - **Login through the customer's provider:** SAML first, with OpenSAML, because the browser carries every message. OIDC needs calls from `app` to the provider, and `app` calls nobody ([ADR-019](019-outbound-scim.md)), so it needs a decision of its own first.
- **When to look again:** when both are needed at once and for many kinds of providers.

## Rationale

Keycloak brings what this IdP lacks, OIDC and the login through other providers, and years of use by many companies. Its flaws are searched for and fixed in public, while few eyes have seen our code. That is the main risk of an own core, and a security review by outsiders before the first customer is the way to lower it.

As a core it would replace at most a third of the backend. The approvals of operators, the plans, the catalog, the journal and the outbound SCIM would stay ours, since Keycloak has nothing like the first three and sends no accounts to services without an extension.

What it replaces would get weaker or harder to change:

- **Isolation:** the database gives each tenant a schema and a role of its own, personal data is encrypted under a key of the tenant, and `ops` can decrypt none of it. Keycloak keeps all realms in the same tables, and its code tells them apart.
- **Own login rules:** login budgets, trusted devices and the policy of a tenant would become plugins of its Authentication SPI, which its documentation calls internal and open to change in any release without notice.
- **One transaction:** a change and its record in the journal commit together. With users in Keycloak they would sit in two systems that have to be kept in step.
- **Many tenants:** signing keys and policies of a tenant's own need a realm per tenant, and releases of 2026 still had regressions with hundreds of realms.

Its size is no reason: it takes about as much memory as our own services.
