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

## Rationale

Whoever changes the ACS URL of a product receives the assertions of every tenant that holds it, which is more than any single tenant request reaches, so a change of the catalog gets the strongest rules `ops` has. Stopping a product hands out no power, and an attack does not wait for a second operator, so it needs none. A shared secret for the API would lie in the database as a hash, pass through the hands of an operator and be replaced by hand, where a public key can be shown, approved and leaked without harm. A third copy of the rules on approvals would have to be kept equal to the second forever. The tenant requests differ: two of their three kinds apply at once, and the CLI, which is no operator, submits them.
