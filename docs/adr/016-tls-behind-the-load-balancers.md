# ADR-016: TLS behind the load balancers

## Status

Accepted.

## Decision

- **`app` and `ops`:** both ports serve TLS 1.2 and 1.3 to their load balancer with an ECDSA P-256 key and a self-signed certificate that `ServerKey` makes at every start. The key exists in the memory of the task alone: no secret, no state, no rotation and no expiry to watch. `prod` and `staging` refuse to start without TLS.
- **The collector:** its certificate comes from the CA of `modules/pki`, because its clients verify it. The first apply in the last 60 days of the certificate replaces the key together with it, and the task definition names the version of the secret that holds the key, so a task never pairs a certificate with another key. An alarm fires 30 days before the end.
- **When to change it:** plain HTTP from the load balancers to `app` and `ops` is an acceptable fallback if this TLS ever costs more than the code of `ServerKey`. It needs VPC Encryption Controls to show that the hardware encrypts the path. A certificate of a CA is worth its key again once a load balancer verifies its targets.

## Rationale

Ending TLS at the load balancer is common, and this TLS stops few attacks:

| Attack | Possible in our VPC | Stopped by TLS to `app` |
|---|---|---|
| A compromised task listens to the traffic of others | No, a VPC delivers a task only its own packets, and ARP cannot be spoofed | Not needed |
| Another server poses as `app` | Only with rights in AWS. AWS authenticates the traffic between a load balancer and its targets [per packet](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/load-balancer-target-groups.html) | No, the load balancer verifies no certificate |
| Stolen rights of an AWS administrator | Yes, the main risk | No, they replace the task or register a target of their own |
| `app` itself is compromised | Yes | No, the requests are in the clear there |
| Somebody taps the hardware or the lines of AWS | Hardly | Yes |

It stays because it costs almost nothing without a stored key. The path carries passwords, TOTP codes and session cookies, ASVS V12.3.3 asks for encryption between internal HTTP services, and customers of an IdP ask for it too. ASVS accepts another transport encryption than TLS, and the Nitro hardware of AWS [encrypts traffic inside a VPC](https://docs.aws.amazon.com/vpc/latest/userguide/vpc-encryption-controls.html), but only VPC Encryption Controls shows and enforces that on every path, which AWS [charges for](https://aws.amazon.com/about-aws/whats-new/2026/03/vpc-encryption-controls-pricing/) by the hour since March 2026. Speed decides nothing: a load balancer reuses its connections, so handshakes are rare. That is an expectation, not a measurement.

A certificate of the internal CA added nothing for `app` and `ops`, since AWS documents that a load balancer accepts self-signed and expired ones, while its keys lay in Secrets Manager and the state, never changed and needed a release after every renewal. The exporters do verify the collector, so there the CA keeps another server from receiving the telemetry.
