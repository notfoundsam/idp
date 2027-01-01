# ADR-019: Accounts in the services of a tenant

## Status

Accepted.

## Decision

- **The IdP keeps the accounts:** for a Service Provider with a connection it creates, updates and deactivates accounts over SCIM 2.0. The feature is `OUTBOUND_SCIM`, and an admin turns it on for each service, after the service answered to its address and token.
- **Everybody with access has an account:** directly or through a group, from the invitation on, so the account waits for the person. A user without an email gets one once there is an address, because a service knows people by it. Our own products take such a user by the username ([ADR-026](026-users-without-an-email.md)). A service gets the address, the name, whether the account is active, and as `externalId` the persistent NameID of this Service Provider, never the ID of the user. No phone, groups or roles.
- **Lost access deactivates:** so does a block. Access given again activates the same account. Only an erasure deletes, and where a service deletes nobody the account is deactivated and the admin sees it.
- **An account that is there is taken over** by its `userName`, and follows the user from then on. Never one that belongs to another user of the tenant, whose address the new one has now. A product gives an account to a user without an email by the `externalId` alone.
- **The wanted state, not the change:** an event says only that something changed. A turn compares everybody with access against the accounts the IdP knows and closes the difference. The first sync, a change, an upgrade, the night and an admin who asks run the same code.
- **Apart from all other work:** the calls have a dispatcher and threads of their own in `worker`, and none is made inside a transaction. `app` calls nobody.
- **A failing service fails no event:** the connection notes the reason and waits from a minute up to an hour, `Retry-After` heard. One account that is refused is skipped until the user changes, the night or an admin. Ten in a row count as a fault of the service.
- **The admins hear of an outage:** one mail each after 24 hours without a call that worked, once for each outage.
- **The operators hear of an outage of our products:** one mail for a product after an hour, with the number of tenants and never their names. Again only when the outage reached another tenant since, and a day later at the earliest. A product that answers even one account with an error of its own counts too, while no other call to it works for the tenant.
- **Pausing changes nothing in the service:** nor does a downgrade, a suspended tenant or a removed connection. Whoever leaves meanwhile keeps the account until the sync is on again.
- **Another address needs the token again,** and the accounts known at the old one are forgotten.
- **A product of ours needs nothing typed:** its SCIM URL is a setting of the catalog ([ADR-017](017-product-catalog.md)), read at every turn, and the admin only turns it on. Another URL reaches every tenant by itself: the accounts known at the old one are forgotten, and the sync goes on at the new one. A product without a URL, one that is stopped and one the tenant holds no more are not called.
- **The IdP signs its calls to a product:** an `ES256` JWT with the origin of the tenant as `iss`, the SCIM URL as `aud` and 5 minutes to live, made for each turn. The key is in the KMS, `worker` alone signs with it, and every tenant publishes the public ones at `/api/product/keys`. They are a list: the first signs, all are published, so a new one is known before it signs.
- **Out of AWS through a proxy:** `worker` reaches the internet only through Smokescreen, two small tasks in the public subnets, which refuses every address that is not public and connects to the one it checked. The private subnets keep no route out, and a deployed `worker` does not start without the proxy.
- **One place calls an address a user gave:** `GuardedHttp`. It takes `https` on port 443 to a public name, follows no redirect, and limits the time and the size of an answer. Of an answer only the status, one of our reasons and the ID of the account are kept, the ID sealed.

## Rationale

SAML tells a service who somebody is at the login and says nothing when they leave, so an account outlives its owner until somebody remembers. That is the gap this closes, and why whoever leaves goes first in every turn.

An event that carried the change would have to come once and in order, and a lost one would leave the account of a leaver active without anybody noticing. Reading the wanted state makes a late, repeated or lost event harmless, at the price of comparing two lists of IDs, which takes milliseconds.

A service of a customer may answer after 15 seconds or never. In the one dispatcher of `worker` it would hold up every mail of every tenant, and inside a transaction it would hold a connection to the database as long.

A deactivation can be undone and a deletion cannot, and most losses of access are a mistake in a group or a change of the team. An erasure is the one case where the person asked for more.

The admins of a tenant can repair a service of theirs and never a product of ours, so its operators have to know, and sooner. Tenants find out one by one, as somebody changes there, so a mail for each would come as a long series about one fault. One `5xx` may be about one account at a service nobody here knows, but in a product of ours it is always a fault to repair.

A shared token for a product would be one secret for every tenant that holds it, stored here and there, and replaced by hand on both sides at once. A signature needs nothing agreed on but the address, names the tenant itself, and is of no use at another product. Each product signs its calls to the IdP the same way.

A check of the address in `worker` alone leaves a gap: between the check and the connection the name can answer differently. Only whoever connects can close it, which a security group, a NAT gateway or a DNS firewall does not. Smokescreen exists for this and is maintained by a company that depends on it, where a proxy of our own would be security code to look after, and Squid needs its list of ranges written by hand. The proxy of AWS Network Firewall costs hundreds of dollars a month for a few calls.

The address of a service is the first one a user chooses for this system to connect to. Whoever could change it without the token could have the token sent to themselves, and whoever chose a private one could reach what no request from outside does.
