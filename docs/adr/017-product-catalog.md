# ADR-017: Product catalog

## Status

Accepted.

## Decision

- **One registration per product:** the platform registers each of its products once in `platform.catalog_products`, owned by the context `catalog`: a name, an entity ID that never changes, one ACS URL, signing certificates and what a response releases. The fields are structured, not a metadata file, so approvers see each value and `ops` parses no XML. The NameID of a product is always persistent.
- **Changes wait:** `REGISTER`, `UPDATE` and `ADD_KEY` are catalog changes with the life of an operator change ([ADR-014](014-hardened-operator-approvals.md)): N approvals by approvers other than the author inside the working hours, a delay of `idp.ops.change-delay`, a veto by any active operator, an alert to every active operator and the security address, and `worker` that checks everything again when it applies. An `UPDATE` names every setting and applies only while the product still has the version it was written against. One change of each kind waits per product.
- **Protection works at once:** any active operator suspends a product for every tenant, or revokes one of its keys, at any hour and without approvals. Only an `UPDATE` with `resume` ends a suspension, so a corrected address and the return of the product wait once. Neither action moves the version, so neither voids a waiting correction.
- **Public keys alone:** a product has at most two ECDSA P-256 public keys, named by their thumbprint of RFC 7638, each held by one product. The backend of a product signs with the private key, which the platform never sees.
- **One life of a delayed change:** `DelayedChange` in the shared kernel holds the rules on approving, scheduling, vetoing and failing for `operators` and `catalog`. Tenant requests keep their own.
- **The CLI only reads** the catalog.
- **A tenant holds products through its requests:** the target of a `CREATE` or `ENTITLEMENTS` request ([ADR-012](012-operator-requests-and-approvals.md)) names the products beside the plan. A request that names none keeps those the tenant holds, which is all the CLI can do.
- **`worker` keeps the Service Providers of a tenant equal to the catalog:** each product the tenant holds becomes a Service Provider in its schema, owned by the product. A change of the catalog or of what a tenant holds publishes an event for each tenant it reaches, and the handler ignores what the event was about: under a lock of the tenant it reads the wanted state and brings the Service Providers to it. No step of provisioning waits for this.
- **Nothing is lost when a product stops:** the Service Provider of a suspended product, or of one the tenant holds no more, is disabled and keeps its assignments and NameIDs. A disabled one is refused like an unknown one, also in the middle of a login, and the last step of a login checks that the ACS URL of the request still belongs to the Service Provider.
- **The tenant decides who, the platform decides where:** an admin assigns and revokes the users of a product and reads its settings, and cannot change or remove it.
- **A tenant that connected the entity ID itself keeps its own:** the product is in `CONFLICT` for that tenant, which `ops` shows, and arrives once an admin removes the other Service Provider.
- **A product signs its own calls:** its backend calls the audience `product` of `app` on the domain of the tenant with a JWT it signs with its private key. `ES256` alone, `iss` the product, `aud` exactly the origin of the tenant, a life of at most 5 minutes. No session opens these paths, and a token opens no other. `app` caches the catalog for 30 seconds, the longest a revoked key keeps working.
- **What a product may do:** give a person access to itself, which creates the user when the tenant has none, and take that access away. It never changes a user who is there, and never removes one from the tenant. It needs no feature of the plan, but the user limit holds.
- **The subject:** the API names a user by the NameID that the SAML responses to this product carry, never by the ID of the IdP, so two products cannot join what they know.
- **Accepted risk of a replay:** no `jti` is kept, so whoever copies a call can repeat it until its token ends. A repeated `PUT` changes nothing. A repeated `DELETE` can take away access that was given again within those 5 minutes. TLS protects the token on its way, and a store of used tokens would make every call depend on Valkey.

## Rationale

Whoever changes the ACS URL of a product receives the assertions of every tenant that holds it, which is more than any single tenant request reaches, so a change of the catalog gets the strongest rules `ops` has. Stopping a product hands out no power, and an attack does not wait for a second operator, so it needs none. A shared secret for the API would lie in the database as a hash, pass through the hands of an operator and be replaced by hand, where a public key can be shown, approved and leaked without harm. A third copy of the rules on approvals would have to be kept equal to the second forever. The tenant requests differ: two of their three kinds apply at once, and the CLI, which is no operator, submits them.

An event that carried the change itself would need every event to come once and in order, and a tenant that missed one would keep an old ACS URL without anyone noticing. Reading the wanted state makes a repeated, late or lost-and-sent-again event harmless. Deleting the Service Provider of a stopped product would give its users new persistent NameIDs on the return, so the product would no longer know them. Replacing a Service Provider that the tenant connected itself would redirect its logins without its consent.
