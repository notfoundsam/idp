# IdP

A multi-tenant SAML Identity Provider for B2B customers.

- **Users** sign in through a Service Provider of their company or directly at the IdP, with an email or a username and a password, TOTP, recovery codes or a passkey, and manage their factors and sessions in the console, where a user without an email can add one. Until then a later login tells them what changed in how they sign in. Browsers they signed in from with MFA or a passkey keep getting in when a flood of sign-ins limits new devices.
- **Tenant admins** manage the users of their tenant, its login policy, its Service Providers and who may use them, one by one or through groups, let in people without an email by a one-time link, as a QR code on the screen or printed for many at once, and read its audit journal, and are mailed when sign-ins to their tenant are limited. The plan of the tenant decides which of these they may change: on `FREE` they keep every protective action, on `HUB` they get every part. A paid action the plan lacks opens an explanation with the sales contact instead, and the Plan page shows what the plan includes. The pages speak English, Russian and Japanese.
- **The directory of a customer**, such as Entra ID or Okta, keeps the users and groups of its tenant up to date over SCIM, and blocks those who leave. An admin without one brings many users in from a CSV file, with emails, usernames or both.
- **Our own products** are registered once and given to a tenant through its request. The backend of a product creates the users of the tenant that need it through an API, with a token it signs itself.
- **Operators** of the platform log in to an operator UI of their own with a passkey, request tenants, their plans and new first admins there or through a CLI, and operators marked as approvers approve each other's requests inside the working hours. None of them has access to the data of a customer. Adding, re-enrolling and removing an operator, changing who is an approver, and re-inviting a first admin take effect a day after the last approval unless any other operator vetoes them, and every step alerts all operators and a security mailbox. Operators have addresses only in the corporate domains of the company. The CLI adds the first operators and makes them approvers.

Each tenant lives in a Postgres schema of its own, and its personal data is encrypted under a key of its own in a KMS. [ADR-001](docs/adr/001-record-architecture-decisions.md) gives the baseline.

## Repository

```
backend/      Kotlin and Spring Boot: one monolith built into app, worker, ops and migrator
frontend/     Vue 3 pnpm workspace: the login and console apps in English, Russian and Japanese, the operator UI, their design system, the API client, end-to-end tests
contracts/    OpenAPI contracts, one per audience
infra/        Terraform for AWS, the release scripts, the headers and routes of the static files, the images of the database bootstrap and the collector
dev-tools/    The local environment of docker-compose.yml
docs/         Architecture, decisions, security, testing, releases
```

## Local environment

The host needs Docker, a JVM to run Gradle and [mkcert](https://github.com/FiloSottile/mkcert). The frontend runs in Docker, so Node is not needed.

```bash
make install   # /etc/hosts entries (asks for sudo), certificates, dependencies, jars
make up        # builds the jars, starts everything, opens https://dashboard.idp.test
make smoke     # checks every service
```

`make up` provisions the tenants `acme` on `HUB` and `globex` on `FREE`, and adds the users `alice@acme.test`, `bob@acme.test` and `carol@acme.test` to `acme` with SimpleSAMLphp as a test SP. `dev-tools/local-operators.sh` invites two operators of `ops`, whose enrolment links land in Mailpit. Their passwords, TOTP secret, the operators and the other services are in [dev-tools/README.md](dev-tools/README.md).

## Commands

```bash
make test        # backend, frontend and the release scripts
make test-e2e    # Playwright against a running `make up`
make test-infra  # terraform test of the modules against a mocked AWS provider
make lint        # ktlint, ESLint and the type check, Terraform, TFLint and actionlint
make build       # every jar and app
make stop        # stops the containers and keeps the data
make clean       # removes the containers and the data
```

`docs/testing.md` lists the rest.

## Documentation

| Document | Holds |
|---|---|
| [docs/architecture.md](docs/architecture.md) | Modules, deployables, the path of a request, where new code goes |
| [docs/adr/](docs/adr/) | Architecture decisions |
| [docs/security/](docs/security/) | The OWASP ASVS Level 2 map, data protection, the crypto inventory, limits, logging, and the runbooks |
| [docs/directory.md](docs/directory.md) | Connecting Entra ID, Okta or another directory to a tenant |
| [docs/provisioning.md](docs/provisioning.md) | Keeping the accounts of users in the services of a tenant |
| [docs/product-api.md](docs/product-api.md) | The API for the backends of our products: the token, the calls and the retries |
| [docs/product-scim.md](docs/product-scim.md) | How one of our products takes the accounts of its users from the IdP |
| [docs/testing.md](docs/testing.md) | Test layers, tools, fixtures and the acceptance criteria |
| [docs/release.md](docs/release.md) | Releasing and rolling back an environment |
| [docs/portability.md](docs/portability.md) | Moving the keys to another KMS and the platform off AWS |
| [infra/terraform/README.md](infra/terraform/README.md) | The AWS environments, their rights and credentials |
| [dev-tools/README.md](dev-tools/README.md) | The local environment |

## Status

The first version is complete in the repository and runs locally. It speaks SAML 2.0 with SP-initiated login, without Single Logout, and operators work in the operator UI of `ops`, served by `ops` itself, and through the CLI.

Before the first customer:

- **Region and domain:** the AWS region and the product domain are placeholders in the `*.example` files of `infra/terraform`, `eu-central-1` and `idp.example.com`. Passkeys are bound to the domain, so it must not change after the first users. `PasswordPolicy` refuses the product name in a password and still names it `idp`.
- **DNS host:** not decided, so Terraform creates no records. The validation records of the certificates, the DKIM records of SES and the record of `ops` are created there by hand, see [infra/terraform/README.md](infra/terraform/README.md).
- **SES:** the domain identity is verified only once its DKIM records exist, and SES sends to unverified addresses only after AWS grants production access in the region. Until then no invitation reaches a customer.
- **VPN:** `ops` answers only to the ranges of `ops_client_cidrs`, which is empty until a VPN to the VPC exists, so the operator UI and its API are unreachable before it, and so is the enrolment of the first operators.
- **Sales contact:** `sales_contact` of `infra/terraform` is a placeholder in the `*.example` files, and without it the console names no contact for Hub.
- **Alarm thresholds:** the alarms on the metrics of the services use the thresholds of the local environment, and those on the ALB, ECS, Aurora and ElastiCache estimates, until a load test on staging measures normal traffic.
- **Staging checks:** eight controls rest in part on AWS Emulator or a mocked AWS provider alone. Their rows in [asvs-l2.md](docs/security/asvs-l2.md) have the status `Staging` and name the check that remains on a staging environment.

## License

MIT. See [LICENSE](LICENSE).
