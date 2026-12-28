# Communications

Every connection of the production environment, who opens it, how it is protected and what the client trusts, and the external services the application relies on. A new connection or a new external service goes here first, together with its egress rule in `infra/terraform`. Locally the same services talk without TLS where `docker-compose.yml` says so, see [Local](#local).

## Rules

- The private subnets have no route to the internet. A task reaches only the security groups its rules name and AWS through the interface endpoints of `interface_endpoints` and the gateway endpoint of S3 (`modules/network`). The egress proxy alone runs in the public subnets, and `worker` alone reaches it (`modules/egress`).
- Every connection is TLS 1.2 or 1.3, but the `CONNECT` of `worker` to the egress proxy, which names a host and carries the TLS of the service inside. Every client but the load balancers verifies the certificate and its name, and trusts for an internal host one issuer alone: the internal CA of `modules/pki`, the RDS roots of the region or the roots of Amazon Trust Services. The images carry no trust store of their own.
- One kind of address comes from a user: that of a service in which `worker` keeps the accounts of a tenant, see [Addresses a user gives](#addresses-a-user-gives).

## Into the environment

| From | To | Protocol | Protection |
|---|---|---|---|
| The canary, a Lambda outside the VPC (`modules/canary`) | CloudFront at `release-smoke.<domain>` | HTTPS | As a browser: the ACM certificate verified against the public roots of its runtime, the WAF and its limits. It signs in as a synthetic user with a password and TOTP |
| Browsers and SPs | CloudFront at `*.<domain>` | HTTPS | ACM certificate of `us-east-1`, `TLSv1.2_2021`, the WAF with limits per viewer address, see [limits.md](limits.md) |
| CloudFront | The static bucket | HTTPS | Origin access control, the bucket policy admits only the distribution |
| CloudFront | Public ALB, `/api/*` and `/saml/*` | HTTPS with the `Host` of the viewer | The prefix list of CloudFront in the security group, the generated `X-Origin-Verify` on every rule, `CloudFront-Viewer-Address` as the one client address |
| Public ALB | `app` on 8080, its health on 8081 | HTTPS | A self-signed certificate whose key `app` makes at every start ([ADR-016](../adr/016-tls-behind-the-load-balancers.md)). The ALB checks the certificate of no target, an AWS limit, and only its security group reaches the ports |
| VPN clients in `ops_client_cidrs` | Internal ALB at `ops.<domain>` on 443 | HTTPS | `ELBSecurityPolicy-TLS13-1-2-Res-2021-06`, the certificate of `*.<domain>`, no other ingress |
| Internal ALB | `ops` on 8080, its health on 8081 | HTTPS | As for `app` |

`ops` has no `CLIENT_IP_HEADER`. The internal ALB adds `X-Forwarded-For`, which keeps what the client sent, and no header that a client cannot forge, so `ops` and its audit record the address of the ALB. The operator is named by their passkey login to `ops` and, for the CLI, by IAM. `app` reads the client address from `CloudFront-Viewer-Address` alone, which CloudFront overwrites.

Operators log in to `ops` itself, on the internal ALB, whose pages come from `ops.jar` and never from S3, so neither the login nor the enrolment of an operator takes the path through CloudFront. The enrolment link that `worker` mails opens `https://ops.<domain>/enrol`, which answers only on the VPN.

## Inside the VPC

| Client | Server | Protocol | Trusted |
|---|---|---|---|
| `app`, `worker`, `ops`, the CLI, `migrator`, the recovery run | Aurora | Postgres with TLS, `verify-full`, and a login with a token of IAM | The RDS root of `ca_cert_identifier` in `DB_TLS_CA` |
| The database bootstrap | Aurora | Postgres with TLS, `verify-full`, as the master user | The same root |
| `app` | ElastiCache Valkey on 6379 | `rediss://` with the AUTH token | The roots of Amazon Trust Services in `VALKEY_TLS_CA` |
| `app`, `worker`, `ops`, the CLI | The collector at `otel-collector.idp.internal:4318` | OTLP over HTTPS | The internal CA in `OTLP_TLS_CA`, the bundle `otlp` of every exporter |
| `worker` | The egress proxy at `egress-proxy.idp.internal:4750` | `CONNECT` over HTTP, and in it the TLS of the service from end to end | Nothing of the proxy: whoever posed as it could only break the connection or see the name of the host, and the certificate of the service is checked by `worker` |
| The egress proxy | Services of tenants and our products | TCP on 443 to a public address it checked itself | It opens no TLS |
| ECS in the task of `worker` | `worker` on `localhost:8081` | HTTP | Its own health check inside the task. The security group of `worker` admits nothing |

The deployed profiles refuse a server of `app` or `ops` without TLS, an OTLP endpoint without TLS or without `OTLP_TLS_CA` (`TlsGuard`), and a login to Postgres with a password or without `verify-full` (`DatabaseLogin`). See [the TLS of Postgres and Valkey](../../infra/terraform/README.md#tls-to-postgres) for the database and the cache.

## To AWS

Every call is HTTPS to the regional name of the service, which the private DNS of the interface endpoint answers, signed with the role of the caller. The AWS SDK and the collector trust the public roots of their platform.

| Service | Callers | Calls |
|---|---|---|
| KMS | `app`, `worker`, `ops`, the CLI, the recovery run | The rights of `infra/terraform/README.md`, Rights in AWS |
| STS | The CLI | `GetCallerIdentity` |
| S3, through the gateway endpoint | `worker`, the recovery run, ECS | The erasure journal, image layers |
| Secrets Manager, ECR | ECS with the execution role of each task | Its secrets and its image |
| CloudWatch Logs | ECS, the collector | The console of each task, the OTLP lines and the EMF metrics, see [logging.md](logging.md) |
| X-Ray | The collector | Spans over OTLP, which X-Ray stores in `aws/spans` |
| SES | `worker` | `SendEmail` with a finished message, from `no-reply@<domain>` alone |

The canary alone runs outside the VPC and calls Secrets Manager at its public regional name, signed with its role, to read `<env>/canary/login`. Lambda writes its lines to CloudWatch Logs, and EventBridge Scheduler invokes it.

## External services

The application relies on AWS alone at runtime: CloudFront, WAF, ACM, S3, the load balancers, ECS on Fargate with Cloud Map, Aurora, ElastiCache, KMS, Secrets Manager, ECR, CloudWatch, X-Ray and SES, and for the canary Lambda and EventBridge Scheduler. GitHub Actions reaches the accounts only through OIDC for releases and Terraform, and Terraform downloads the RDS and Amazon Trust Services roots at plan time. The one connection out of AWS is that of `worker` through the egress proxy to the services a tenant connected, below.

## Addresses a user gives

An admin of a tenant chooses one kind of address: that of the SCIM API of a service in which the IdP keeps the accounts of its users ([ADR-019](../adr/019-outbound-scim.md)). Operators choose the same for a product of ours, with approvals and a delay. `worker` alone calls either, through `GuardedHttp`: HTTPS on port 443, the certificate and its name verified against the public roots of the JVM, no redirect, and every address behind the name must be public.

The name could answer otherwise a moment later, so in AWS `worker` checks no address and hands the name to the egress proxy, Smokescreen in the image of `infra/egress-proxy`. It resolves the name once, refuses it when no address is public, and connects to the very address it checked, so an answer that changes in between gains nothing. Refused are the private and shared ranges, loopback, link-local with the metadata addresses of AWS, their spellings in IPv6, and the proxy itself. Two tasks run in the public subnets, take connections from `worker` alone, reach port 443 alone and hold no rights in AWS. A deployed `worker` does not start without `EGRESS_PROXY`.

A tenant chooses its services, so no list of hosts can stand in the proxy. A `worker` in the wrong hands could therefore send what it reads to a server on the internet through it. What it connected to stays in `/<env>/egress-proxy` for a year, and `worker` can change none of it.

Every other address comes from configuration that Terraform sets: the database, Valkey, the collector, the KMS region and SES. A tenant chooses none of them:

- **SAML.** Metadata of an SP is uploaded as a file, never fetched from a URL. The IdP never connects to an ACS URL: the browser posts the response there.
- **Mail.** The address of a user is a recipient, and every message goes to SES. Links in a mail use the stored host of the tenant, never the request.
- **Keys.** `worker` creates the KEK of a tenant and stores its URI. The scheme of the URI selects an adapter, whose address is configuration.
- **Host.** The `Host` of a request selects a tenant among the stored domains and opens no connection.

Without a route out and with egress to named groups alone, a fault in `app`, `ops` or `migrator` that took an address from a request could still reach nothing outside these lists, and one in `worker` only public addresses.

## Local

`docker-compose.yml` runs the same services with fixed test credentials. Traefik terminates TLS with the certificate of mkcert, and `app` and `ops` serve plain HTTP behind it with `SERVER_TLS_ENABLED=false`, which the deployed profiles refuse. Postgres, Valkey, OpenBao, Mailpit and LGTM listen without TLS on the compose network.
