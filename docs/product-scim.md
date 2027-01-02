# Accounts in a product

How one of our products takes the accounts of its users from the IdP over SCIM 2.0 (RFC 7644): created before the first login, kept up to date, and deactivated when somebody leaves. For the team of the product. The decisions are in [ADR-019](adr/019-outbound-scim.md), and [product-api.md](product-api.md) is the other direction, how a product brings users to the IdP.

A product can do without: its users then arrive with their first login, and the product never learns that they left.

## Before the first call

1. Serve SCIM 2.0 at one URL for every tenant, such as `https://api.wiki.example/scim/v2`: `https` on port 443 with a public name and a certificate of a public CA, without a query.
2. Check the token of every call as below, and answer `401` to anything else.
3. Give the URL to an operator, who enters it as **SCIM URL** of the product in `ops`. It waits for approvals and a delay of 24 hours, as every setting.
4. The admin of a tenant that holds the product and has the plan Hub turns it on in the console. Until then nobody calls you for this tenant.

## The token

Each call carries `Authorization: Bearer <JWT>`, which the IdP signs with a key that never leaves its KMS. No secret is agreed on, so there is none to keep.

| Part | Value | Check |
|---|---|---|
| Header `alg` | `ES256` | Exactly this. Never take the algorithm from the token |
| Header `kid` | The key, by its thumbprint of RFC 7638 | One of the published keys |
| `iss` | The origin of the tenant, such as `https://acme.example.com` | A tenant your product serves. Check it before you read anything from there |
| `aud` | Your SCIM URL as `ops` shows it, without a slash at the end | Exactly yours, so a token for another product opens nothing |
| `iat`, `exp` | Seconds since 1970, 5 minutes apart | Not over, at most 5 minutes apart, 30 seconds of skew |

**The tenant is what the token says.** One URL serves every tenant, so an account belongs to the `iss` it came with. Look accounts up by the tenant and the ID, never by the ID alone, or one customer reads and changes the users of another.

**Which issuers you serve** is your list: the tenants you know from the logins and the calls you make to them. A pattern such as `https://<name>.<the domain of the IdP>` does too. An issuer nobody checked could name a server of the caller, with keys of the caller.

**The keys** are a JWK set at `GET <iss>/api/product/keys`, the same at every tenant, without a login. Keep them for 5 minutes, as `Cache-Control` says, and read them again when a `kid` is unknown, but at most every 30 seconds. A new key is published before it signs, so nothing has to be done for a rotation.

[`dev-tools/scim/token.mjs`](../dev-tools/scim/token.mjs) does all of this in Node without a library, and `token.test.mjs` beside it lists what has to be refused. The local environment runs it against the real `worker`, in [products](../dev-tools/README.md#products) whose pages show each call. `dev-tools/product.sh` adds one. With a JWT library name the algorithm, the issuer and the audience in the call, none of them is checked by default everywhere.

## Calls

| Call | When | Answer |
|---|---|---|
| `GET /ServiceProviderConfig` | When a tenant turns the product on, and after an outage | `200` with `patch.supported` |
| `GET /Users?startIndex=1&count=1` | The same | `200` with `totalResults` |
| `POST /Users` | Somebody gets access | `201` with your `id`. `409` when you know this `externalId` or `userName` in this tenant already |
| `GET /Users?filter=externalId eq "…"`, then `userName eq "…"` | After a `409`. Without an email only the first | `200` with the account in `Resources` |
| `PATCH /Users/{id}` | A name, an address or a username changed, somebody lost the access or got it back | `200` or `204`. `404` when the account is gone |
| `DELETE /Users/{id}` | The user was erased in the IdP | `204`, or `404` when it is gone |

Without `PATCH` say `"patch": {"supported": false}`. The IdP then reads the account and writes it back whole with `PUT`.

An account comes as

```json
{
  "schemas": ["urn:ietf:params:scim:schemas:core:2.0:User"],
  "externalId": "the subject",
  "userName": "ada@acme.example",
  "displayName": "Ada Lovelace",
  "name": { "formatted": "Ada Lovelace", "givenName": "Ada", "familyName": "Lovelace" },
  "emails": [{ "value": "ada@acme.example", "type": "work", "primary": true }],
  "active": true
}
```

A `PATCH` holds operations `replace` with a `path` for the same attributes, for a lost access `active` alone, and `remove` with the path `emails` for a user without an email.

- **`externalId` is the subject:** the NameID of the user's logins to your product, and the `subject` of the product API. It never changes, so know the user by it and never by the address or the username.
- **Somebody without an email** has the username as `userName`, such as `00123`, and no `emails`. An email that comes later takes its place, and one that goes gives it back. So take a `userName` without an `@`, accept a `remove` of `emails` also when there are none, and never send a mail to a `userName`.
- **A username you know already** ends in a conflict unless the `externalId` is the same: the number may be another person in your product. An admin sees it in the console and has to settle it.
- **Whom you brought yourself:** answer `409` when the `externalId` is one the product API gave you. The IdP then finds that account and keeps it from there on, so nobody is there twice.
- **`active: false`** is the end of the access: end the sessions of the user in your product, and keep the data. The same account becomes active again when the access comes back. A `DELETE /api/product/users/{subject}` of yours leads to it too.
- **`DELETE`** follows an erasure, for which the person may have a legal right. Remove what you hold of them.

## Pace and failures

The calls for one tenant come one after another, several tenants at once. Answer within 15 seconds.

- `429` or `503` with `Retry-After` slow the IdP down for this tenant, up to an hour.
- `401`, `404` on `/Users`, a timeout, a wrong certificate and ten refused accounts in a row stop the tenant for a while: a minute at first, an hour at most. After an hour the operators of the platform get a mail, after a day the admins of the tenant.
- `400` or another `4xx` skips the one account until the user changes, until the night or until an admin asks. A `5xx` skips it too, and it is tried again within the hour. When nothing else works for this tenant for an hour, the operators of the platform get a mail, even for one account.

Every call can come twice. Nothing is lost while you are down: the IdP compares what it wants with what it knows and sends the difference.

## Another URL

An operator changes it in `ops`, with approvals and the delay. The IdP forgets the accounts at the old one and creates everybody at the new one, for every tenant that turned the product on, without anybody doing anything there. So move the accounts first, and answer `409` for those you know.
