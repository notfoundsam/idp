# Keeping the accounts in a service

For the admin of a tenant who wants the accounts of their users in Slack, GitHub or another service to follow the IdP. The service has to take SCIM 2.0, and the tenant needs the plan Hub. The decisions are in [ADR-019](adr/019-outbound-scim.md).

## What it does

| In the IdP | In the service |
|---|---|
| A user is let into the service, directly or through a group | An account, also before the user accepted the invitation |
| Name or address changes | The same there |
| The user is blocked or loses the access | The account is deactivated |
| The user is let in again | The same account is active again |
| The user is erased | The account is deleted. Where the service deletes nobody it is deactivated, and the console says so |

The service gets the address as `userName` and `emails`, the name as `name` and `displayName`, whether the account is `active`, and as `externalId` an identifier that only this service gets. No phone, no groups, no roles.

A service knows people by their address, so a user without an email gets no account. A product of the platform takes them by their username.

The IdP keeps one name. The last word goes out as the family name and the rest as the given name.

An account with the same `userName` that is there already is taken over: from then on it follows the user, and is deactivated when they leave. That holds for the account of whoever administers the service too, so keep one admin of the service who does not come from the IdP.

## Setting it up

1. In the service look for provisioning, SCIM or user sync. It gives you an address, such as `https://api.example.com/scim/v2`, and a token. The address has to be `https` on port 443 with a public name.
2. In the console open the service, then **Set up accounts**, and enter both. The IdP tries them at once.
3. Let in the users and groups the service is for, look at the number of people, then turn it on.

A change reaches the service within a minute, and a first sync of 10,000 users takes a few minutes, as fast as the service answers.

## Our own products

A service that came with the platform needs no address and no token: open it, then **Set up accounts**, and turn it on. A product that takes no accounts says so on the same page. The rest is as above, except that you cannot change the address, and when the product does not answer there is nothing for you to mend.

## When something is wrong

| The console says | What to do |
|---|---|
| The service does not accept the token | Create a new token in the service and enter it with **Change the connection**. The accounts stay |
| Nothing answers at this address, or the answer is not SCIM | Check the address, often `/v2` or `/scim` is missing at the end |
| The certificate does not hold, or the address lies in a private network | The service has to be reachable from the internet with a valid certificate |
| The service does not answer, asks us to call less often, or answered with an error of its own | Nothing. The IdP tries again, first after a minute, later once an hour. Every admin gets a mail after a day |
| The service does not take this account | Look into the service: often no licence is left, or it refuses the domain of the address. The IdP tries again at night and when the user changes |
| The user has no email | Nothing in the service. The account comes by itself once the user has an email |
| The email or username belongs to another account there that we cannot take over | Rename or delete that account in the service |

**Send everything again** repeats every account, for a service that lost some.

## Stopping

A pause, a plan without this feature and removing the connection change nothing in the service. Whoever leaves the organisation after that keeps the account there until it is on again, or until somebody deactivates it by hand.
