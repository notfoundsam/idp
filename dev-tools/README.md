# Local environment

The host needs Docker, also for compiling the backend, a JVM to run Gradle, and [mkcert](https://github.com/FiloSottile/mkcert). Node is not needed: the frontend runs in Docker. The scripts of `dev-tools/agent` and their tests need Python 3.

```bash
make install   # /etc/hosts entries (asks for sudo), certificates, dependencies, jars
make up        # builds the jars, starts everything, opens the dashboard
make up-observability  # the same with Grafana LGTM, see Observability
make smoke     # checks every service
make stop      # stops containers and keeps data
make clean     # removes containers and data
make cleanup   # removes /etc/hosts entries and certificates
```

After a backend change run `make jars`, then `docker compose restart app`. The services run on the image of `backend/Dockerfile` without its jar, which `make up` builds. It has no shell, so `docker compose exec app` runs only `java`, and `docker compose cp` takes files out.

## Services

| URL | Service |
|---|---|
| https://dashboard.idp.test | Homer, links to everything |
| https://mail.idp.test | Mailpit |
| https://sp.idp.test/simplesaml/ | SimpleSAMLphp, test Service Provider (`admin` / `admin`) |
| https://expenses.idp.test, https://time-clock.idp.test | Products of ours, played by `scim`: their accounts, what the IdP sent them, and their login. More with `dev-tools/product.sh` |
| https://ops.idp.test | `ops`, the operator UI and its API |
| https://acme.idp.test, https://globex.idp.test | Tenants, `/api` and `/saml` go to `app`, `/login/` and `/console/` to `nginx` |
| https://grafana.idp.test | Grafana, only after `make up-observability`, also on http://localhost:3000, whose port `IDP_GRAFANA_PORT` changes |

`scim` is a service that takes accounts over SCIM 2.0, for the provisioning page of a service in the console: the address is `http://scim:8080/scim/v2` and the token `local-scim-token`. It keeps the accounts in memory and has no address outside the compose network. To see them:

```bash
docker compose exec scim node -e "fetch('http://scim:8080/scim/v2/Users', { headers: { Authorization: 'Bearer local-scim-token' } }).then((it) => it.json()).then((it) => console.log(it.Resources))"
```

The same service plays our products at `http://scim:8080/<product>/scim/v2`, where they take only tokens the IdP signed and check them with `dev-tools/scim/token.mjs`, the example for the teams of our products.

### Products

`Expenses` and `Time Clock` are there from the start, and `acme` holds both. A script adds others, which look and work the same but for what it is told:

```bash
dev-tools/product.sh new "Team Wiki" --tenant acme --users 200   # registers it, gives it to acme and hires 200 people there
dev-tools/product.sh new "Team Wiki" --no-patch --slow 700       # the same product, changed: whole accounts alone, slow answers
dev-tools/product.sh new "Attendance" --kind clock --tenant acme # people clock in and out there, as in Time Clock
dev-tools/product.sh list
dev-tools/product.sh reset "Team Wiki"                           # forgets its users and its history
```

`new` registers the product in the catalog and gives it to each `--tenant` through a request, both approved at once by a local operator (`local-product` of `worker`). Its host is its name, `team-wiki.idp.test`. Traefik asks `scim` for the hosts every two seconds, so nothing restarts. Where `/etc/hosts` names the domains, the script says which line to add.

A product has three pages, for the tenant in the field **Company**, `acme` at first, and they follow by themselves:

- **Product** is what its people use. **Sign in with the IdP** is a login over SAML, which asks for MFA. Then they clock in and out, hand in expenses, or write notes, by the `--kind`. An erased user leaves nothing behind, a blocked one is signed out at once and keeps the data.
- **Users** is what the admin of the product sees, with how each account came: its own from `--users`, over SCIM, through the product API or by a first login. **Add** and **Let go** call the [product API](../docs/product-api.md), and **Bring all into the IdP** does it for everybody the IdP does not know from here. Whom the IdP does not know at all gets an invitation in Mailpit.
- **Behind the scenes** shows every call of the IdP and to it, with its body, every login and every session that ended. **Trouble** makes the product refuse the calls of the IdP or stay silent, to see what the console says and, after an hour, the operators.

What to try:

- **One user, two products, any plan:** add an address in `Time Clock`, and the IdP creates the user and mails one invitation. Add it in `Expenses` as well: the IdP knows the user, so there is no second account and no second mail, but each product gets a subject of its own. One login then opens both. Without an email add a username, such as `00123`: no mail leaves, and an admin makes the QR code in the console.
- **A company that comes with its users:** give a tenant two products with `--users`, bring all of the first into the IdP and then all of the second. **Behind the scenes** counts whom the IdP knew already. On `FREE` it stops at the user limit.
- **Accounts from the IdP, on `HUB`:** log in to the console of `acme` as an admin, whom `reinvite-local` of `worker` invites under any address, see [Operator](#operator), open the product under the services, let people in and turn its accounts on. Then change or block somebody there with the product beside it. People of `--users` who are in the IdP as well keep their account.

`--users` always hires the same people in the same order, so five in one product are among the two hundred of another. The data of a product stays in the volume `idp-products` over a restart, and starts empty once the database was reset, since the catalog then gives the product another ID. `product-ids` writes the catalog down for `scim` on every `up`. A login checks the SAML Response with `infra/deploy/saml.mjs`, whose packages `make up` installs.

Only `EGRESS_ALLOW_LOCAL=true` of `app`, `worker` and `ops` allows such an address, and the deployed profiles refuse that.

Debug ports: `app` 5005, `worker` 5006, `ops` 5007. Postgres listens on `127.0.0.1:5432`.

## Frontend

`frontend` installs the dependencies and runs `vite build --watch` for every app into the `idp-web` volume, so a change is served after a reload of the page. `nginx` serves that volume as S3 behind CloudFront would: `/` leads to `/console/`, a path of an app without a file gets its `index.html`, files under `assets/` are immutable and a missing one is a `404`. Old chunks stay in the volume, as in S3 after a release. The pages of `ops` go into `frontend/apps/ops/dist` instead, which `ops` mounts in place of those that Gradle packs into `ops.jar`, see [Operator](#operator).

The headers of the static files live in `infra/web/security-headers.json`, and `nginx-config` renders them into the nginx config on every `up`. After changing either file run `docker compose up -d --force-recreate nginx-config nginx`.

In AWS the CloudFront Function `infra/web/spa-rewrite.js` does what `nginx.conf.template` does. Both follow the cases of `infra/web/spa-routes.json`: `make test-frontend` runs the function on them, `make smoke` nginx. A new route goes into all three files.

The links of mails, `/invite`, `/reset-password` and `/confirm-email`, and `/add-device` of the QR code for a new device get the `index.html` of the login app, which reads the token from the URL fragment. The QR code for a user without an email leads to `/invite` or `/reset-password` too. To try it, invite somebody with a username alone in the console of `acme`, and scan the code with a phone that reaches the tenant, or open the copied link in a private window. What changes in how such a user signs in is told at their next login. Compose sets `LOGIN_NOTICE_HOLD` to `PT0S` for that, while an environment tells it only once it is 15 minutes old.

`make test-e2e` runs the Playwright tests of `frontend/e2e` in the `e2e` container against the running environment. It first hands SimpleSAMLphp the metadata of `acme`, copies the mkcert CA into `dev-tools/certs` and runs `dev-tools/e2e-invitation.sh`, which reinvites `invitee@acme.test`, `passkey@acme.test`, `account@acme.test`, `admin@acme.test`, `services@acme.test`, `mobile@acme.test`, `axe@acme.test`, `directory@acme.test`, `import@acme.test`, `provisioning@acme.test`, `expenses@acme.test`, `handover@acme.test`, `printing@acme.test` and `floor@acme.test` as admins of `acme`, and `admin@globex.test`, `deputy@globex.test` and `mobile@globex.test` as admins of `globex`, through the `reinvite-local` command of `worker`, which requests the re-invites and approves them as the local approver, see [Operator](#operator), and waits until `worker` applied them after `OPS_CHANGE_DELAY`. It then puts `operator@ops.test`, `onboarding@ops.test`, `approver@ops.test`, `changes@ops.test`, `reviewer@ops.test`, `vetoer@ops.test`, `scheduler@ops.test`, `publisher@ops.test` and `curator@ops.test` back to invited operators of `ops` through the `local-operators` command of `worker`, each with a new enrolment link in Mailpit, so every spec of `ops` enrols a fresh virtual authenticator. The `mobile` users belong to the Playwright project `mobile`, a phone, and `axe@acme.test` to the accessibility checks. It also sets the user limit of `globex` to 1 through an entitlement request, below those three, so `frontend/e2e/admin-plans.spec.ts` finds a FREE tenant over its limit, as after a downgrade. `frontend/e2e/acceptance.spec.ts` creates two tenants on every run, one under a random `onb-*` subdomain and one under a generated `t-*` subdomain, through requests that `onboarding@ops.test` submits and `approver@ops.test` approves in the operator UI, and leaves them offboarding, so they disappear after the waiting period of `idp.tenants.offboarding-grace`. `frontend/e2e/admin-sp.spec.ts` rotates the signing key of `acme` and writes its new metadata into `dev-tools/simplesamlphp/metadata`, which the `e2e` container mounts. A report of a failed run stays in `frontend/e2e/playwright-report`. CI runs the same steps in the job `e2e`, half of the specs on each of two machines.

Every local request reaches `app` from the one address Traefik sets, so compose raises every limit by caller a hundredfold with `THROTTLE_MULTIPLIER`. To try the real limits, run `THROTTLE_MULTIPLIER=1 docker compose up -d app`. `app` refuses the setting in the `prod` profile.

The API types in `packages/api-client` are generated from `contracts/openapi` and committed. After a contract change run `docker compose run --rm frontend corepack pnpm --filter @idp/api-client generate`, or `make test-frontend` fails.

## Domains

`*.idp.test` is used instead of `.local`, which macOS reserves for mDNS. HTTPS is required everywhere because passkeys and `Secure` cookies need it outside `localhost`.

`/etc/hosts` has no wildcards, so `dev-tools/domains.sh` lists every domain. Add a new tenant there and run `make dns-mapping`. If you create tenants often, point `idp.test` at `127.0.0.1` with dnsmasq instead.

`IDP_DOMAIN` in `.env` puts the environment under another domain, for example on a server, see below. Compose passes it to the services, SimpleSAMLphp, the e2e tests and k6, and `dev-config` writes it into the metadata of the test SP and the links of the dashboard on every `up`. A change of the domain on existing volumes needs `make clean`, since the tenants keep the domains they were created with.

## A server behind its own proxy

A server can run the same environment with the same commands while a proxy of its own already holds 80 and 443. Copy `dev-tools/shared-traefik.env` to `.env` in the root of the checkout: compose then publishes Traefik on `127.0.0.1:8443` and `127.0.0.1:8180` and Grafana on `127.0.0.1:3001`, and the Makefile hands the scripts `CAROOT` and `IDP_DOMAIN`. A machine without `.env` keeps 80, 443, 3000 and `idp.test`.

Give the server a domain of its own, one that the DNS of the network resolves to it, such as `idp.example.internal`. Then the laptop and a phone reach the tenants directly, and the local environment of the laptop keeps running beside it. The proxy passes TLS for that domain and its subdomains through to `127.0.0.1:8443` by SNI, without terminating it, and only from the server itself, its Docker networks and the network of the people who use it: `make smoke` and `fetch-idp-metadata.sh` reach the tenants on `127.0.0.1:443`, the `e2e` and `k6` containers through `host-gateway`. In Traefik:

```yaml
tcp:
  routers:
    idp:
      rule: HostSNIRegexp(`^(.+\.)?idp\.example\.internal$`)
      entryPoints: [websecure]
      middlewares: [idp-local]
      service: idp
      tls: { passthrough: true }
  middlewares:
    idp-local:
      ipAllowList:
        sourceRange: ["127.0.0.1/32", "172.16.0.0/12", "192.168.1.0/24"]
  services:
    idp:
      loadBalancer:
        servers: [{ address: "127.0.0.1:8443" }]
```

The certificate comes from the laptop, whose browser already trusts its mkcert CA, and the key of that CA stays there. So the server runs neither `make install` nor `make setup-ssl`, which would make a CA of its own. On the laptop `IDP_DOMAIN=<domain> make setup-ssl` issues `dev-tools/certs/<domain>.pem` and `<domain>-key.pem`. Copy both into `dev-tools/certs` of the server, put the `rootCA.pem` of the laptop (`mkcert -CAROOT`) in a folder there and set `CAROOT` to it in `.env`. Then install a JDK for Gradle and run `make dns-mapping frontend-install jars` once: the server itself may not ask the DNS of the network, so its `/etc/hosts` maps the domain to `127.0.0.1` like on the laptop.

Grafana opens at `https://grafana.<domain>` like the other tools, and without a domain of its own through `ssh -N -L 3001:127.0.0.1:3001 <server>` at http://localhost:3001. Without a domain of its own the server keeps `idp.test`, and the laptop reaches it through `ssh -N -L 443:127.0.0.1:443 <server>` while the local environment is stopped.

A machine runs one environment: the compose project is `idp` in every checkout, so `make up`, `make test-e2e` and `make load` of two checkouts share the same containers and data. `./gradlew check`, the linters and `make test-infra` run side by side.

## Database

`migrator` runs on every `up`, connects to Postgres as `idp_owner`, and migrates `platform` and every tenant schema. Then `role-passwords` sets the passwords of the roles the migration created, because secrets do not belong in migrations. In AWS no role has one, see [ADR-005](../docs/adr/005-database-roles-and-connections.md).

`dev-tools/postgres/init.sql` only runs on an empty volume, so after it changes run `make clean`.

`app`, `worker` and `ops` connect under their own roles, and every tenant transaction sets its role with `SET LOCAL`. `worker` also connects as `provisioner` to create tenant schemas. A new role that logs in goes into `dev-tools/postgres/role-passwords.sql`.

`worker` records erased users and deleted tenants by ID in a file in the `idp-erasures` volume, apart from the database. After restoring the database, apply them again with `docker compose run --rm -e REAPPLY_ERASURES=true migrator`, see [the runbook](../docs/security/restore-runbook.md).

In the `local` profile `worker` requests the tenants `acme` and `globex` as `local-seed` and approves them as `local-seed-approver`, as two operators of `ops` would, then provisions them from the outbox event like any other tenant. `acme` starts on the plan `HUB`, so its admins see every paid part of the console, and `globex` on `FREE` with `CUSTOM_SUBDOMAIN` granted, so it keeps its address. A later start of `worker` leaves a tenant that exists as it is, whatever changed on it, so put `acme` back on `HUB` after trying another plan on it, see [Operator](#operator). `make up` returns after the tenants are active, because the health check of `worker` waits for it. A new or changed tenant reaches `app` within `idp.tenants.cache-ttl`, 30 seconds by default.

Before the tenants it registers the products `Expenses` and `Time Clock` in the catalog, without the delay, and `acme` holds both while `globex` holds none, so the console of `acme` shows services that no admin changes. `scim` plays them, see [Products](#products). Some e2e tests answer at the address of `Expenses` themselves, and call the product API with its key in `frontend/e2e/support/product.ts`, whose public half the seed registers. Each run leaves one `reader-*@acme.test` in `acme`.

`worker` then adds fixtures to `acme`, once, so a restart changes nothing:

| User | Password | TOTP secret | Test SP |
|---|---|---|---|
| `alice@acme.test` | `local-fixture-password-acme` | `JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP` | Assigned |
| `bob@acme.test` | `local-fixture-password-acme` | `JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP` | Not assigned |
| `carol@acme.test` | `local-fixture-password-acme` | `JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP` | Not assigned |

The test SP is SimpleSAMLphp, registered from `dev-tools/simplesamlphp/sp-metadata.xml` with the email and the display name released. It signs with `rsa-sha256`, because SimpleSAMLphp 2.5.3 verifies no RSA-PSS.

## SAML

SimpleSAMLphp needs the metadata of `acme`, whose certificate is created at provisioning. After the first `make up` on fresh volumes, and after a key rotation, run:

```bash
dev-tools/simplesamlphp/fetch-idp-metadata.sh
```

Then https://sp.idp.test/simplesaml/whoami.php logs in through `acme` and shows the NameID, the attributes and the authentication context it received. Tenants created before the SP registry have no SAML identity, so `make clean` first if `/saml/metadata` answers `404`. `SamlInteropTest` runs the same configuration in a container.

## Release smoke test

`make release-smoke` sets up the synthetic tenant of the release smoke test on `release-smoke.idp.test` as [docs/release.md](../docs/release.md#the-synthetic-tenant) does in an environment: the operator CLI requests it on the plan `HUB` with its own subdomain and the local approver of `worker` approves it, see [Operator](#operator), and `dev-tools/release-smoke.mjs` accepts the invitation of `admin@release-smoke.test` through the API, registers the test SP of `infra/deploy`, invites a synthetic user with TOTP and assigns it. The login of that user lands in `dev-tools/release-smoke/login.json`, outside git. A second run changes nothing while the file exists, so delete it after `make clean`.

`make smoke-sso` runs `infra/deploy/smoke-sso.mjs` in the `release-smoke` container against that tenant, as the workflow `Deploy` runs it against an environment. Each run takes a TOTP code, so a second run in the same 30 seconds waits for the next one.

## Operator

`ops` answers on `ops.idp.test` only, with the operator UI of `frontend/apps/ops` at `/` and its API under `/api`. An operator logs in with a passkey alone, and a call of the API without a session gets 401. The UI is English only, with values of its own for the tokens of `@idp/ui`, and a banner on every page names the environment, `local` here from `OPS_ENVIRONMENT_LABEL`. Gradle packs `frontend/apps/ops/dist`, which `make ops-web` builds, into `ops.jar`. Locally `ops` serves that folder mounted from the build of the `frontend` service instead, so a change shows after a reload.

Local operators come from a one-off run of `worker`. Each address becomes an invited approver, or one put back to invited with its passkeys and sessions gone, and `worker` mails it a link to enrol a passkey, which lands in Mailpit. `dev-tools/local-operators.sh` does this for `first@ops.test` and `second@ops.test`, or for the addresses it is given, after deleting their older mails. Every address must be in `ops.test`, the only domain of `OPS_OPERATOR_EMAIL_DOMAINS` locally, as an operator change that adds an operator in the UI also needs. Open a link in a browser that offers passkeys, enrol one, and log in at https://ops.idp.test. The command goes through the break-glass with no quorum or cap of approvers to stop it, on the provisioner connection, and runs only in the `local` profile:

```bash
dev-tools/local-operators.sh
docker compose run --rm --no-deps worker java -jar /app/service.jar local-operators ada@ops.test grace@ops.test
```

The e2e tests use addresses of their own, so they leave these alone. In an environment the first operators come from the break-glass of the CLI and the later ones from operator changes in the UI, see [infra/terraform/README.md](../infra/terraform/README.md#operators) and [ADR-013](../docs/adr/013-operator-accounts.md). A database from before operator accounts may still hold the tenant `ops-sso`, and Docker the volume `idp_idp-ops-metadata`. Nothing uses either any more: offboard the tenant with the CLI, or let `make clean` drop it with all other local data, and remove the volume with `docker volume rm idp_idp-ops-metadata`.

The CLI is a one-off run of the same image. In production IAM decides who may start it and `sts:GetCallerIdentity` names the actor of each run, session included. Locally the actor is `local-operator`.

```bash
docker compose run --rm --no-deps ops java -jar /app/service.jar cli
```

Without an operation it prints the usage. It exits with 1 when an operation is refused and with 2 on wrong arguments.

The CLI submits tenant requests, lists them, reads them and cancels any pending one that a run of the CLI submitted, but never approves one: another operator does, in the UI of `ops`. It shows the contact of a request as `***@<domain>`, and of a rejection reason only whether there is one. Suspending, resuming, offboarding and cancelling the offboarding need no approvals. It lists the operators with `operators`, and changes them only by the break-glass, `break-glass-add <display-name> <email>` and `break-glass-reenrol <operator-id>`, which act only while fewer than N+1 operators can log in, and `break-glass-grant-approver <operator-id>`, which acts only while fewer than N+1 approvers can, see the [runbook](../docs/security/tenant-admin-recovery-runbook.md#no-operator-can-approve). Each run alerts every active operator and the security address, at any hour. It never submits an operator change: operators add, re-enrol, remove and make or unmake approvers of each other in the UI.

Locally the second operator is `worker`: a one-off run of its image approves every pending request as `local-seed-approver`, as `LocalSeed` does, and prints what it approved. A request it may not apply it rejects, so it stops no later run, and it then exits with 1. It runs only in the `local` profile and refuses any other. `reinvite-local <tenant-id> <contact>…`, with as many tenants as needed, also requests re-invites as `local-seed` and approves them in the same run, which spares the e2e tests a JVM for each. So a local tenant changes its plan, grants and limits through an entitlement request, which names the whole target state, for example to see `acme` as a FREE tenant does:

```bash
acme=$(docker compose exec -T postgres psql -U postgres -d idp -tAc "select tenant_id from platform.tenant_domains where domain like 'acme.%'")
docker compose run --rm --no-deps ops java -jar /app/service.jar cli request-entitlements "$acme" FREE --grant CUSTOM_APPS --limit MAX_USERS=5
docker compose run --rm --no-deps worker java -jar /app/service.jar approve-local
docker compose run --rm --no-deps ops java -jar /app/service.jar cli request-entitlements "$acme" HUB
docker compose run --rm --no-deps worker java -jar /app/service.jar approve-local
```

`app` serves a change within `idp.tenants.cache-ttl`, 30 seconds, and the console reads it on the next page load. `make test-e2e` expects `acme` on `HUB` without grants or overrides.

The console names the sales contact on the Plan page and wherever it explains a Hub feature. `app` reads it from `SALES_CONTACT`, an `https:` or `mailto:` link, and does not start with any other value; without one the console shows no contact. Compose sets `mailto:sales@idp.test`, and another value in `.env` takes effect after `docker compose up -d app`.

### Approving a request

An operator approves in the UI of `ops`:

1. Log in at `https://ops.<domain>` with a passkey.
2. Open a pending tenant request from the list at `/`, or a pending operator change from `/operators`. It shows its target, its approvals and the approvals it needs, the setting of now.
3. Approve it, or reject it with a reason.

The author never approves or rejects their own request or change, and the target of an operator change never decides it either, so each one needs `OPS_REQUIRED_APPROVALS` other operators who are approvers, 1 locally and `ops_required_approvals` of Terraform in an environment. Any active operator submits, rejects and cancels, but an operator who is no approver gets `403` with `approver_required` when it approves. An operator change `GRANT_APPROVER` makes an active operator an approver once every other active approver approved it, and `REVOKE_APPROVER` takes the flag with `OPS_REQUIRED_APPROVALS` approvals; locally `OPS_APPROVER_GRANT_COOLDOWN` is `PT0S`, so a grant may follow the last one at once, and `OPS_MAX_APPROVERS` is 10. The last approval of an operator change schedules it, and `worker` applies it `OPS_CHANGE_DELAY` later, 10 seconds locally and `ops_change_delay` of Terraform, `PT24H` by default, in an environment; until then the page shows `SCHEDULED`, and any active operator but its target vetoes it with a reason at any hour (`POST /api/operator-changes/{id}/veto`), which makes it `VETOED` for good; a change that a rule refuses by then shows `FAILED` with its reason. A re-invite request waits the same way after its last approval, and any active operator vetoes it (`POST /api/requests/{id}/veto`); a new tenant and an entitlement request apply at once. Scheduling, a veto, an apply and a failure of either, and every break-glass run, `local-operators` included, mail every active operator and the security address, `security@ops.test` locally (`OPS_SECURITY_ALERT_EMAIL`), all in Mailpit. Locally the second operator of `dev-tools/local-operators.sh` approves from another browser profile, or `approve-local` approves the tenant requests, never an operator change; the local `worker` counts its approvals when it applies a re-invite. The API takes the same calls, such as `POST /api/requests/{id}/approve` and `POST /api/operator-changes/{id}/approve`, each `POST` with the `__Host-csrf` cookie echoed in the header `X-CSRF-Token`. `contracts/openapi/ops.yaml` describes every call.

Submitting and approving happen only inside the working hours of `ops`, which `GET /api/session` names, and answer `409` with `outside_working_hours` and the next opening outside them, in the UI and in the CLI alike. Locally they are open all day, every day (`OPS_WORKING_HOURS_*` in `docker-compose.yml`), and in an environment they come from `ops_working_hours` of Terraform.

## Observability

The services log one JSON object per line, so `docker compose logs app` shows JSON, see [logging.md](../docs/security/logging.md). `app`, `worker` and `ops` send traces, logs and metrics over OTLP only when they get `OTEL_EXPORTER_OTLP_ENDPOINT`, and metrics also need `OTEL_METRICS_EXPORTER=otlp`. Spring Boot maps these OpenTelemetry variables to its own properties. `make up` passes neither, so the services export nothing. Compose passes them on from the shell, so a shell that sets them for something else sends telemetry there.

`make up-observability` starts `grafana/otel-lgtm` under the `observability` profile and points the services at it. Every local request is sampled. Grafana with Tempo, Prometheus and Loki opens at https://grafana.idp.test and http://localhost:3000 as `admin` / `admin`, and the data stays in the `idp-lgtm` volume.

A request span carries `tenant_id`. In Tempo, search with TraceQL, for example `{ resource.service.name = "app" && span.tenant_id = "<id>" }`. In Loki a line carries `tenant_id` and `correlation_id` as structured metadata, for example `{service_name="worker"} | correlation_id = "<id>"` follows a request into the events it published. Metrics take about a minute to appear, because they are pushed once a minute.

`dev-tools/lgtm` provisions the dashboard IdP overview in the folder IdP and the alerts of `logging.md`, both read only in Grafana: change the files and restart LGTM. The alerts fire in Grafana only and send nothing. The Services row of the dashboard reads the metrics of Micrometer, among them the latency of requests, which `app` and `ops` export as a base-2 exponential histogram that Prometheus keeps as a native one. The JVM and RED dashboards that LGTM brings expect the metric names of the OpenTelemetry Java agent and stay mostly empty.

LGTM takes about 730 MiB when idle and about 790 MiB after a few hundred requests, while `app`, `worker` and `ops` take 330 to 410 MiB each. Measured on 2026-11-02 with `docker stats`.

`make stop` and `make clean` include LGTM. `make up` alone leaves a running LGTM as it is.

### Load tests

The k6 scenarios in `dev-tools/k6` run in `grafana/k6` under the `load` profile and send their metrics to LGTM, so start `make up-observability` first:

```bash
make load SCENARIO=login                 # password logins of alice up to the second factor, one after another
make load SCENARIO=saml RATE=5           # logins through SimpleSAMLphp with the session of one full login
make load SCENARIO=throttle              # 150 flows a second in globex, until Throttle refuses with 429
```

`DURATION` and `RATE` change the run. The numbers find bottlenecks and regressions, not the capacity, which staging measures. The Load tests row of the dashboard shows them by `testid`. The SAML scenario needs the metadata of `acme` in SimpleSAMLphp, see [SAML](#saml). The throttle scenario fills the bucket of the address in `globex` for about a minute, and leaves `acme` alone.

### Grafana for Claude Code

[mcp-grafana](https://github.com/grafana/mcp-grafana) lets Claude Code query traces, metrics and logs. It is added in the local scope, so it stays in `~/.claude.json` for this checkout and its token never reaches the repository.

1. In Grafana open Administration → Users and access → Service accounts, add one with the `Viewer` role and create a token for it.
2. Add the server with the token:

   ```bash
   claude mcp add --scope local grafana -e GRAFANA_SERVICE_ACCOUNT_TOKEN=<token> \
     -- docker run --rm -i --network idp_default \
       -e GRAFANA_URL=http://lgtm:3000 -e GRAFANA_SERVICE_ACCOUNT_TOKEN \
       grafana/mcp-grafana:2.1.1 -t stdio \
       --enabled-tools=prometheus,loki,tempo --disable-write --usage-stats=disabled
   ```

`--enabled-tools` leaves only the Prometheus, Loki and Tempo tools, and `--disable-write` drops every tool that changes Grafana. A `Viewer` token could not change anything either. The data sources have the UIDs `prometheus`, `loki` and `tempo`. The server runs in the compose network, so it works only while LGTM runs.

## Secrets

Every credential here is for local use only. OpenBao stores its data in a volume and is unsealed by `openbao-init` on every `up`, because keys must survive a restart as long as Postgres keeps data encrypted with them. Its token is `local-dev-token`, and `local-ops-token` given to `ops` can only encrypt with `platform-contacts`. Provisioning gives each tenant a KEK there and `openbao-init` creates the `platform-contacts` KEK and the key `platform-signing`, with which the IdP signs its calls to products, so wiping the OpenBao volume without Postgres leaves tenant keys and the contacts of tenant requests unreadable.
