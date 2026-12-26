# AWS infrastructure

Terraform for staging and production. Each environment lives in an AWS account of its own.

| Path | Holds |
|---|---|
| `bootstrap/` | The state bucket with its KMS key, the GitHub OIDC provider and the roles GitHub Actions assume. Applied once per account by hand |
| `environments/<env>/` | The root of an environment: network, ECR, static bucket, ECS cluster, internal CA, telemetry, alarms, canary, database and PgBouncer, Valkey, keys, erasure journal, mail and the services. The output `services` holds what each service gets beside the database |
| `modules/network` | VPC without a route to the internet, AWS services through VPC endpoints, a security group per workload, the public ALB and the internal one of `ops` |
| `modules/app` | The services `app`, `worker` and `ops`, the one-off tasks `migrator`, `recovery` and `cli`, their execution roles, the rules of `app` on the public listener and the listener of `ops` on the internal ALB |
| `modules/iam` | The task role of each task and the key policies of the platform KEK and of tenant KEKs |
| `modules/registry` | ECR repositories with immutable tags |
| `modules/canary` | The Lambda of `infra/deploy/canary.mjs` that signs in to the synthetic tenant every 5 minutes, its schedule, role, log group, login secret and alarm |
| `modules/release` | The rights of the role `deploy` and the SSM parameter `/<name>/release`, the settings that the release workflow reads first |
| `modules/static` | The bucket of the frontend files, read only by CloudFront |
| `modules/edge` | The distribution of the tenant domains `*.<domain>` with the function of `infra/web/spa-rewrite.js` for the routes of the apps, the headers of `infra/web/security-headers.json` and the cache policies of chunks and pages in front of the bucket, and `/api/*` and `/saml/*` uncached to the ALB. Its WAF, the certificates of both, the HTTPS listener of the ALB and the ingress of the ALB from CloudFront alone |
| `modules/cluster` | The ECS cluster and the private DNS namespace `idp.internal` |
| `modules/pki` | The internal CA and the server certificates it issues to PgBouncer, `app`, `ops` and the collector, their keys in Secrets Manager |
| `modules/telemetry` | The OpenTelemetry Collector of `infra/otel-collector`, the log groups of OTLP and of spans with their retention, Transaction Search of X-Ray and the read policy of the on-call engineers |
| `modules/alarms` | The CloudTrail trail of the account with its bucket and log group, the alarms on the metrics of the services and of AWS, on the trail and on the WAF, the events of RDS, ElastiCache and AWS Health, and the topics they notify |
| `modules/data` | RDS, the bootstrap tasks and PgBouncer, see `infra/pgbouncer` and `infra/db-bootstrap` |
| `modules/valkey` | ElastiCache Valkey with TLS and the AUTH token of `modules/keys`, reachable from `app` alone |
| `modules/keys` | The platform KEK and the generated secrets: the role passwords, the AUTH token of Valkey, the HMAC key of Throttle and the origin header of CloudFront. Its ephemeral resources keep it out of `make test-infra`, so the modules that use the secrets plan there |
| `modules/erasure-journal` | The bucket of the erasure journal under Object Lock, see `docs/security/restore-runbook.md` |
| `modules/mail` | The domain identity of SES with its DKIM keys and the SMTP credentials for one sender |

The region and the domain are variables, and only the `*.example` files hold placeholders. Both must be chosen before the first customer: passkeys are bound to the domain, so changing it later locks every user out.

`make lint-infra` checks formatting, validates every root without its backend and runs TFLint. `make test-infra` runs `terraform test` of the modules against a mocked provider. Neither reads state or calls an AWS API.

## Setting up an environment

1. In the account of the environment, apply `bootstrap/` with a copy of `terraform.tfvars.example`. Its state stays local: it holds no secret, and every resource in it can be imported again.
2. In GitHub, create the environments `<env>-infra` for the `terraform` role and `<env>` for the `deploy` role, both with required reviewers and with the deployment branch `main` alone. The OIDC trust checks only the environment, so this rule and the ref check of `Deploy` and `Rollback` keep a branch with a changed workflow away from the roles. A token of one environment cannot assume the role of the other. Give `<env>` the variables `AWS_REGION` and `AWS_DEPLOY_ROLE_ARN`, the ARN of the role named by the output `deploy_role_name`.
3. Write `environments/<env>/backend.hcl` from `backend.hcl.example` with the outputs of the bootstrap, and `terraform.tfvars` from its example. Then `terraform -chdir=environments/<env> init -backend-config=backend.hcl`.
4. Apply `module.registry` alone with `-target`, build `infra/pgbouncer`, `infra/db-bootstrap` and `infra/otel-collector` for ARM64, and push them to ECR under `infra_image_tag`. Create the certificates as the section Edge describes, then apply the environment. For a later `infra_image_tag` see [Images of infra](#images-of-infra).
5. Create the records of the output `dkim_records` at the DNS host, which verify the domain at SES, and request production access for SES in the region of the environment. Until both are done SES sends only to verified addresses, and no invitation reaches a customer.
6. Run the `owner` step of the database bootstrap, below.
7. Run the workflow `Deploy` with `skip-smoke`, which only the first release of an environment may set. It runs `migrator` and `role-passwords`, the other two steps of the bootstrap, and replaces the revisions that the apply gave the services.
8. Add the first operators with the CLI `break-glass-add` and make them approvers with `break-glass-grant-approver`, as [Operators](#operators) describes: `ops_required_approvals` + 1 of them, four with the default of 3, so a change can be approved by approvers other than its author.
9. Add every later operator through an operator change in the UI of `ops`, which the approvers approve and `worker` applies `ops_change_delay` later unless an operator vetoes it. The CLI submits no operator change, and its break-glass refuses once enough operators can log in.
10. Set up the synthetic tenant of the smoke test as [docs/release.md](../../docs/release.md#the-synthetic-tenant) describes. Every later release signs in there.
11. Set up the user of the canary as [docs/release.md](../../docs/release.md#the-canary) describes, then set `canary_enabled` and apply.

## Edge

Every tenant domain is a subdomain of `domain` and reaches one CloudFront distribution:

| Path | Origin | Cache | Plain HTTP |
|---|---|---|---|
| `/login/assets/*`, `/console/assets/*` | S3 | A year | Redirect |
| `/api/*`, `/saml/*` | The ALB, with every header, cookie and the query string of the viewer | None | Refused |
| Everything else | S3 behind the function: `/` leads to `/console/`, pages get their `index.html`, other paths a `404` | None | Redirect |

`app` selects the tenant by the `Host`, so CloudFront passes it on, and the certificate of the ALB matches it. The edge caches no error either: the cache key holds no `Host`, and an error of one tenant would reach the others. A missing file in S3 is therefore a `403`, as CloudFront may not list the bucket, and the error pages of a distribution cannot turn it into a `404` without replacing the errors of the API too.

The bucket holds the files of each app under `<app>/`, the live pages at `<app>/index.html`, and per release `releases/<version>/manifest.json` with the list of its files and the pages at `releases/<version>/<app>/index.html`, which the function never routes to. `infra/deploy/release-assets.mjs stage` uploads a build with the `Content-Type` that nginx serves locally, `activate` marks the release live in its manifest and copies its pages into place, also for a rollback, and `prune-assets.mjs` deletes what no manifest of a release live in the last 30 days or of the previous release lists. The scripts call the AWS CLI with the role `deploy`, and no lifecycle rule expires a current object by age.

CloudFront takes certificates and web ACLs only from `us-east-1`, so the environment has a second provider `aws.us_east_1`.

Nothing reaches the ALB past CloudFront and its WAF:

- **WAF:** the web ACL of the distribution limits each client address, see `docs/security/limits.md`. Behind CloudFront every request would come from an edge server, so only the edge can count by the viewer.
- **Security group:** the ALB takes HTTPS only from the managed prefix list `com.amazonaws.global.cloudfront.origin-facing`. It weighs 55 of the 60 inbound rules a security group takes by default, so the group of the ALB gets no other ingress.
- **Origin header:** the prefix list admits the distributions of every AWS account, so CloudFront also sends `X-Origin-Verify` with a generated value, and the listener answers `403` without it. Every rule that forwards to a service has to require it too, with the output `origin_header` of the module as the name and `module.keys.origin_header_value` as the value. A request with the header that no rule takes gets `404`.
- **Client address:** the origin request policy of `app` adds `CloudFront-Viewer-Address`, which CloudFront overwrites when a viewer sends it, and the output `services` hands `app` its name as `CLIENT_IP_HEADER`. `app` reads the address from that header alone and never from `X-Forwarded-For`, which keeps what the client sent.

The plan cannot prove that CloudFront overwrites the address a client sends, so a new environment is checked once: from one client, start 31 flows in a minute, each with another forged `CloudFront-Viewer-Address`. The last one must get `429`, as all of them count under the real address of the client.

DNS hosting is not decided, so Terraform creates no records. On the first apply:

1. Create the certificates alone: `terraform apply -target=module.edge.aws_acm_certificate.cloudfront -target=module.edge.aws_acm_certificate.alb`.
2. Create the records of the output `certificate_validation_records` at the DNS host and keep them, ACM renews through them.
3. Apply everything. The apply waits until ACM issues both certificates.
4. Point `*.<domain>` at the output `distribution_domain_name`.

## Services

Every task runs the image `<repository>:<release>` with a read-only root. The JVM keeps its temporary files in a volume at `/run/idp`, which ECS fills from the image.

| Task | Runs as | Reached by | Database |
|---|---|---|---|
| `app` | ECS service | The public ALB: `/api/*` and `/saml/*` with the origin header, on 8080 over HTTPS | `app_runtime` through PgBouncer |
| `worker` | ECS service | Nobody. It sends mail to SES on 587 through the interface endpoint | `worker_runtime` through PgBouncer, `provisioner` directly |
| `ops` | ECS service | The internal ALB at `ops.<domain>`, on 8080 over HTTPS | `ops_runtime` through PgBouncer |
| `migrator` | One-off task, output `one_off_tasks` | Nobody | `idp_owner` directly |
| `recovery` | One-off task of the `migrator` image with `REAPPLY_ERASURES=true`, only after a restore, see `docs/security/restore-runbook.md` | Nobody | `idp_owner` directly |
| `cli` | One-off task of the `ops` image, output `one_off_tasks` | Nobody | `ops_runtime` through PgBouncer |

The ALBs check the health of `app` and `ops` over HTTPS on the management port 8081, which only they reach. `worker` checks its own readiness. Staging runs the Spring profile `staging`, production `prod`: both refuse what the local environment allows, and only `staging` lets a load test set `THROTTLE_ENABLED=false` on `app`. `modules/app` refuses the profile `local`, a profile set through the output `services` and any JDWP option.

`ops` answers only on the internal ALB, whose security group admits HTTPS from `ops_client_cidrs`, the private ranges of the VPN, and nothing while the list is empty. Create the record `ops.<domain>` towards the output `ops_alb_dns_name`, beside the wildcard of the edge: it resolves to private addresses. The ALB keeps a browser on one task of `ops` for 30 minutes, as `ops` keeps its sessions in memory, and `ops` has no `CLIENT_IP_HEADER`: no header of the ALB carries an address that a client cannot forge, so it records the address of the ALB.

`ops_required_approvals` of each environment, 3 by default, is how many distinct approvers approve a tenant request, such as a new tenant, a plan change or a re-invite, or an operator change, before it applies. Any active operator submits, but only an operator marked as an approver approves, and neither the author nor the target of an operator change counts. It reaches `ops`, the CLI and `worker` as `OPS_REQUIRED_APPROVALS`, and `modules/app` refuses anything but a whole number from 1. The environment needs that many approvers besides the author of a request, so N + 1 in all. Applied, `ops` takes it with the next release, or at once with the input `full`, as Releases says.

`ops_max_approvers` of each environment, 5 by default, is the most operators who are approvers at once, invited ones included. It reaches `ops`, the CLI and `worker` as `OPS_MAX_APPROVERS`, and both `modules/app` and `ops` refuse less than `ops_required_approvals` + 1.

Approvers change by operator changes in `ops`: `GRANT_APPROVER` needs every other active approver, and at least `ops_required_approvals`, and `REVOKE_APPROVER` needs `ops_required_approvals`. `ops_approver_grant_cooldown` of each environment, `P30D` by default, is how long after a grant applied the next one may be submitted or apply, so a colluding quorum cannot fill the set at once; the break-glass grant does not count. It reaches `ops`, the CLI and `worker` as `OPS_APPROVER_GRANT_COOLDOWN`, and `modules/app` refuses anything but an ISO-8601 duration of days, hours, minutes and seconds. `ops_change_delay`, `PT24H` by default, is how long after its last approval `worker` applies an operator change or a re-invite request, so the other operators can still veto it; it reaches the same three as `OPS_CHANGE_DELAY`, and `modules/app` refuses zero as well. `worker` checks every rule of `ops` again when it applies a change, so it gets the approvals, the approvers, the cooldown, the domains and the delay.

`ops_operator_email_domains` of each environment, required, lists the domains of the company's mailboxes, such as `["example.com"]`. An operator change that adds an operator, and `break-glass-add`, take only an email whose part after the `@` is one of them exactly, so a subdomain needs an entry of its own, and the domain is checked again at the last approval and when `worker` applies the addition. It reaches `ops`, the CLI and `worker` as `OPS_OPERATOR_EMAIL_DOMAINS`, none of which starts without it, and `modules/app` refuses an empty list or anything but lowercase DNS names.

`ops_security_alert_email` of each environment, required, is a mailbox outside the operators' control, such as a shared security inbox or a ticket system, and need not be in `ops_operator_email_domains`. When an operator change or a re-invite request is scheduled, vetoed, applied or failed, and on every break-glass run, `worker` mails every active operator and this address. It reaches `worker` alone as `OPS_SECURITY_ALERT_EMAIL`, which does not start without one address, and `modules/app` refuses anything but one address in a lowercase DNS domain.

`ops_working_hours` of each environment holds the time zone of the operators, required, such as `{ zone = "Europe/Berlin" }`, and the window in which they submit and approve tenant requests and operator changes: `start` and an exclusive `end` as `HH:MM`, 10:00 and 15:00 by default, `24:00` for midnight, and `days`, `MON-FRI` by default, or a list such as `MON,WED,FRI`. Outside it `ops` and the CLI answer `outside_working_hours` with the next opening, while rejecting, cancelling, vetoing and the break-glass work at any hour. It reaches `ops` and the CLI as `OPS_WORKING_HOURS_ZONE`, `_START`, `_END` and `_DAYS`, and `worker` the zone alone, in which its alerts show when a scheduled change takes effect, and both `modules/app` and `ops` refuse a malformed time, a start not before the end, an unknown day or a range that runs backwards.

The output `one_off_tasks` names the family of each one-off task, whose latest revision the last release or rollback registered with its images. `recovery` is the exception: no release registers it, so before a recovery run apply the environment with `release` set to the image tag that `app` runs. A one-off task runs with its network from the same output and its arguments in `overrides`:

```bash
aws ecs run-task --cluster <cluster_name> --launch-type FARGATE \
  --task-definition <one_off_tasks.cli.task_definition> \
  --network-configuration "awsvpcConfiguration={subnets=[...],securityGroups=[...],assignPublicIp=DISABLED}" \
  --overrides '{"containerOverrides":[{"name":"cli","command":["cli","suspend","<tenant-id>"]}]}'
```

### Operators

An operator logs in to `ops` with a passkey alone, whose relying party is `ops.<domain>`, and enrols it from a link that `worker` mails through SES. `modules/app` names the environment to `ops` as `OPS_ENVIRONMENT_LABEL`, which its UI shows on a banner on every page. The first operators of an environment come from the break-glass of the CLI, which needs no approval:

1. With the record `ops.<domain>` and `ops_client_cidrs` in place, run the one-off task `cli` with `["cli","break-glass-add","<display-name>","<email>"]` for each operator, `ops_required_approvals` + 1 in all. It prints the ID of the invited operator, and `["cli","operators"]` lists them with whether each is an approver. Make each of them an approver with `["cli","break-glass-grant-approver","<operator-id>"]`.
2. `worker` mails each a one-time link to `https://ops.<domain>/enrol`, valid for 72 hours, so whoever runs the CLI never sees it. The operator opens it on the VPN, enrols a passkey and logs in.
3. An operator who lost every passkey, or whose invitation expired, gets a new link through `["cli","break-glass-reenrol","<operator-id>"]`.

`break-glass-add` refuses once `ops_required_approvals` + 1 operators are active or hold a live invitation, and `break-glass-grant-approver` once that many approvers do or `ops_max_approvers` operators are approvers already. `break-glass-reenrol` refuses once that many operators other than the one it re-enrols are active, since then an operator change can re-enrol it, and it renews an expired invitation only where `break-glass-add` would still invite someone. When more operators lost their passkeys than that leaves room for, the runbook rebuilds the quorum with a raised `OPS_REQUIRED_APPROVALS` for one run. From then on operators add, re-enrol and remove each other, and grant and revoke the approver flag, through operator changes in the UI, and the break-glass acts again only while too few of them can log in, see [the runbook](../../docs/security/tenant-admin-recovery-runbook.md#no-operator-can-approve). The guard protects against mistakes, not against whoever may start the CLI, who reaches the database credentials of `ops` anyway, see [ADR-013](../../docs/adr/013-operator-accounts.md) and [ADR-014](../../docs/adr/014-hardened-operator-approvals.md). The approvals of tenant requests and of operator changes are done in the UI, see "Approving a request" in [dev-tools/README.md](../../dev-tools/README.md#approving-a-request).

## Releases

The workflow `Deploy` of `.github/workflows/deploy.yml` releases to the GitHub environment of the same name with the role `deploy`, and `Rollback` returns to the release before. Both read the parameter `/<name>/release` of `modules/release` and leave the logic to `infra/deploy`. Terraform creates the services with the revisions of `release` and ignores their task definition afterwards:

- **Revisions:** a release registers a revision of `app`, `worker`, `ops`, `migrator` and `cli` from the latest one of each family, with the images of the release, so a change that an apply registered goes out with the next release, or at once with the input `full`. Only the image tags, and in `app` `APP_VERSION` and `MIN_CLIENT_VERSION`, change. Terraform never deregisters a revision.
- **What is live:** the revision of `app` tells it. Its images are the backend, `APP_VERSION` the frontend in place, and its tags the release, the commits of both sides and, as on every revision of a service, the revision the service ran before.
- **Paths:** a side goes out when one of its paths changed since its live commit. The frontend alone keeps the images that run and still rolls the services out for `APP_VERSION`, the backend alone keeps the pages, whose version `app` goes on naming. The pages of `ops`, `frontend/apps/ops`, are packed into `ops.jar`, so they belong to the backend side with the shared packages and the lockfile they build from, and roll out and back with the revision of `ops`.
- **Order:** the checks of `docs/security/dependencies.md` on the registries, the SBOMs and the time frames, the images of `infra/` under `infra_image_tag` when ECR lacks them, the same time frames for the OS packages of every image that will run, `cli kms-check` with the new image, which encrypts with the platform KEK and stops the release while KMS is unusable, `migrator`, `role-passwords`, the new files, `app`, `worker` and `ops` one after the other, `migrator` again, the pages, the smoke test of [docs/release.md](../../docs/release.md#the-synthetic-tenant), five minutes in which no alarm of the output `release_alarms` of `modules/alarms` goes to ALARM after the rollout started, the git tag `release/<env>/<version>`, the pruning of old files and the code of the canary. The deployment circuit breaker rolls a failed service back, and the workflow then rolls back what moved.
- **Canary:** once the smoke test ran and the release is verified, `infra/deploy/release-canary.mjs` ships the code of the canary to the function that the parameter names, see [Canary](#canary). It comes last, so a failed update fails the run, rolls nothing back and skips neither the tag nor the pruning. A release whose plan rolls nothing out or skips the smoke test leaves the function as it is, and `infra/deploy` alone triggers no rollout, so a change to the canary ships with the next release, or at once with the input `full`.
- **Rollback:** first the pages of the previous release, then the revision each service ran before, then the one-off tasks with its images. Migrations stay, expand is compatible with the old code. The canary keeps its code.
- **Shutdown:** ECS drains a task from its target group for 30 seconds, then stops it and kills it 60 seconds later. `app` and `ops` finish their requests within 20 seconds, `worker` its requests and running jobs within 40.

### Images of infra

`infra_image_tag` names the images of `infra/pgbouncer`, `infra/db-bootstrap` and `infra/otel-collector`. Tags in ECR are immutable, so a change to one of them needs a new tag:

1. Build all three for ARM64 from `main` and push them to ECR under the new tag.
2. Set the tag as `infra_image_tag` of the environment and apply. Terraform rolls out PgBouncer and the collector, and the next release registers `role-passwords` with the new image.

Push first. A release pushes a missing tag itself, but it rolls out neither PgBouncer nor the collector: an apply before the push fails to pull the image, the circuit breaker returns both to the old one, and nothing deploys the new one later.

## Rights in AWS

Each task runs as a task role of its own from `modules/iam`, apart from the execution role with which ECS pulls the image and reads the secrets of that task alone. The output `task_role_arns` names them, and so does CloudTrail for every call of a service.

| Task | Platform KEK | Tenant KEKs | Erasure journal | Else |
|---|---|---|---|---|
| `app` | | `Decrypt` | | |
| `worker` | `Decrypt` | `CreateKey` and `EnableKeyRotation` while provisioning or moving, `Encrypt`, `Decrypt`, aliases, `ScheduleKeyDeletion` at offboarding | `PutObject` | |
| `ops` | `Encrypt` | | | |
| `cli` | `Encrypt` | | | `GetCallerIdentity`, which AWS answers to anybody |
| `migrator` | | | | |
| `recovery` | | `Decrypt`, `DeleteAlias`, `ScheduleKeyDeletion` | `ListBucket` | |

A tenant KEK appears at runtime, so no IAM policy can name it. `worker` attaches the policy of the output `tenant_kek_policy` of `modules/iam` to every key it creates, as `KMS_AWS_KEY_POLICY`, and that policy grants the rights in the table. IAM holds only the calls that name no key and those on the aliases `alias/tenant-*`. A change to the policy reaches only keys created afterwards, so older keys need `PutKeyPolicy` one by one. The platform KEK exists before the services, so IAM grants its rights by its ARN.

The key policies let the account grant the rest through IAM, as the default policy does, and deny for everybody, the root user included:

- `ops` and `cli` everything on a tenant KEK and everything but `Encrypt` on the platform KEK, so they store a contact and never read one.
- `Decrypt` of a tenant KEK beside `app`, `worker` and `recovery`, of the platform KEK beside `worker`.
- `ScheduleKeyDeletion` of a tenant KEK beside `worker` and `recovery`, of the platform KEK to every task.
- `ReEncrypt*` and `CreateGrant` on both.

They match principals by `aws:PrincipalArn`, which still matches a role created again under the same name, where a principal in the policy would stop matching. Changing a key policy stays possible for the account and lands in CloudTrail.

Every task role denies every call of CloudWatch Logs, X-Ray and CloudWatch, so no task reads, shortens or deletes what it logged, see Telemetry. Every task role denies `ecs:ExecuteCommand`, and `ops` and `cli` deny every call of Secrets Manager, so neither opens a shell in `app` or reads the password of `app_runtime`, whatever is granted later. `migrator` runs every release with no rights in AWS: only `recovery` may destroy KEKs and read the journal, and `modules/app` refuses `REAPPLY_ERASURES` on any other task.

The role `deploy` of a release reads its parameter, pushes to the repositories of the environment and pulls from them for the scan of the images, writes the static bucket, registers and tags revisions, updates `app`, `worker` and `ops`, runs `migrator`, `cli` and `role-passwords` in the cluster, reads the secret `<name>/release/smoke-login` of the smoke test and the state of the alarms it watches, reads and updates the code of the function of the canary and of no other, and passes only the task and execution roles of those tasks, to ECS tasks alone (`release.tftest.hcl`). It passes neither the role of `recovery` nor its own, nor that of `terraform`, and it deregisters no revision. Rolling out `worker` already runs a new image with the role of `worker`, so whoever holds `deploy` holds what `worker` may do: only a run from `main` in the environment, approved by a reviewer, gets the role. The same holds for the code of the canary, which runs with the role that reads `<name>/canary/login`.

## Database bootstrap

RDS has no superuser, so `idp_owner` is created by the master user, whose password RDS keeps in a secret that only the bootstrap task may read. Run each step as a one-off task with the network from the output `bootstrap_network`:

```bash
aws ecs run-task --cluster <cluster_name> --launch-type FARGATE \
  --task-definition <bootstrap_task_definitions.owner> \
  --network-configuration "awsvpcConfiguration={subnets=[...],securityGroups=[...],assignPublicIp=DISABLED}"
```

1. `owner`, once on a new instance: creates `idp_owner` and `provisioner` with their passwords from Secrets Manager and hands the database to `idp_owner`, as `dev-tools/postgres/init.sql` does locally.
2. `migrator`, which creates the runtime roles. Every release runs it.
3. `role-passwords`, as `idp_owner`: sets the passwords of `app_runtime`, `worker_runtime` and `ops_runtime` from Secrets Manager. Every release of the backend runs it after `migrator`, so a new role gets its password.

PgBouncer starts before that, and its connections fail until step 3 is done. Every step is safe to repeat.

## Upgrading Postgres

`db_engine_version` of each environment pins Postgres to a minor version, such as `18.7`, and RDS upgrades nothing on its own: a Multi-AZ instance upgrades both nodes at once, which takes the database down for minutes. A new version goes through an RDS Blue/Green deployment. RDS builds a second Multi-AZ instance from a snapshot, the green one, replicates the running one into it and switches the names over.

**The cost:** writes stop, usually for under a minute. Requests that wait longer than about 10 s fail, and the services recover by themselves. Alarms on those failures may fire. The green instance is paid for while it exists, and it loads its blocks from the snapshot as they are first read, so queries can be slower for a while.

**When:** as `docs/security/dependencies.md` says, and always before the running minor version reaches its end of standard support in the [release calendar](https://docs.aws.amazon.com/AmazonRDS/latest/PostgreSQLReleaseNotes/postgresql-release-calendar.html). Staging goes first, then production with the same version. The switchover does not wait for the maintenance window, Saturday 18:00 to 19:00 UTC: the apply switches as soon as the green instance is ready, which takes a while. Time the run on staging and start the apply of production early enough for the switchover to fall into the window.

**Until step 6 below is done** there is no release and no rollback, and nothing provisions or deletes a tenant: no operator approves a request for a new tenant, none may be provisioning at the start, and no offboarding may end its waiting period in that time, since `worker` then drops the schema of the tenant. The page of a tenant in `OFFBOARDING` in `ops` shows that date; cancel an offboarding that would end too early and start it again afterwards. A release migrates and sets role passwords, and the switchover would cut it off halfway, as it would a provisioning or a deletion.

Before the upgrade:

1. Only for an instance that was created before these settings: apply its parameter group alone, `terraform -chdir=environments/<env> apply -target=module.data.aws_db_parameter_group.this`, then reboot it once, `aws rds reboot-db-instance --db-instance-identifier idp-<env> --force-failover`, since `rds.logical_replication` is static. The other settings of the instance then arrive by steps 2 to 8, with `db_engine_version` at the version it runs.
2. Take a snapshot. The apply deletes the old instance with its automated backups, and point-in-time recovery of the new one starts with the green instance:
   ```bash
   aws rds create-db-snapshot --db-instance-identifier idp-<env> --db-snapshot-identifier idp-<env>-before-<version>
   aws rds wait db-snapshot-available --db-snapshot-identifier idp-<env>-before-<version>
   ```
3. Turn off the management of the master password by RDS, which Blue/Green does not support. RDS deletes its secret. The random password is stored nowhere, and nothing needs it:
   ```bash
   aws rds modify-db-instance --db-instance-identifier idp-<env> --no-manage-master-user-password \
     --master-user-password "$(openssl rand -hex 32)" --apply-immediately
   aws rds describe-db-instances --db-instance-identifier idp-<env> \
     --query 'DBInstances[0].[DBInstanceStatus,MasterUserSecret]'
   ```
   Go on once the status is `available` and the secret `null`.

The upgrade:

4. Raise `db_engine_version` in `terraform.tfvars` and apply the instance alone. A full apply fails while there is no secret:
   ```bash
   terraform -chdir=environments/<env> apply -target=module.data.aws_db_instance.this
   ```
   The plan changes `engine_version` of the instance and replaces nothing. Terraform creates the deployment, switches over, deletes the old instance, whose deletion protection it turns off first, and then the deployment.

After it:

5. Turn the management back on, which creates a new secret, and wait until the instance is `available`:
   ```bash
   aws rds modify-db-instance --db-instance-identifier idp-<env> --manage-master-user-password --apply-immediately
   ```
6. `terraform -chdir=environments/<env> apply`, which hands the new secret to the database bootstrap. Releases and approvals may go on.
7. Check the version with `describe-db-instances` and sign in to a tenant. PgBouncer keeps an address for 15 s, longer than the 5 s AWS asks for, so it may connect to the old instance, which refuses writes, until that is deleted. If writes still fail as read-only, redeploy PgBouncer.
8. Delete the snapshot of step 2 within 30 days, `aws rds delete-db-snapshot`: the erasure journal outlives a backup by days, not for good, see `docs/security/restore-runbook.md`.

If the apply fails before the switchover, the old instance keeps serving. Look for a deployment and a green instance left behind, delete them, and do steps 5 and 6. If it fails after the switchover, the new instance serves: delete the deployment and, its deletion protection turned off first, `idp-<env>-old1` by hand, then do steps 5 and 6.

**Other changes of the instance:** with `blue_green_update` every change of the instance but `deletion_protection` and tags, such as its class, a window or its CA, is a Blue/Green deployment too and takes steps 2 to 8. A change of the parameters alone is none.

**End of standard support:** RDS upgrades an instance whose minor version reached it, in place and in the maintenance window, whatever the settings say. If that happened, set `db_engine_version` to the version the instance runs before the next apply, which would otherwise try to downgrade, and RDS refuses that.

**Major versions** are not covered, and `allow_major_version_upgrade` is off. Their Blue/Green deployment replicates logically: it needs `rds.logical_replication`, a primary key on every table (`PrimaryKeysTest`), no schema or role change from the creation of the green instance to the switchover, and a new parameter group. Plan one as a change of its own with the [limitations of RDS](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/blue-green-deployments-considerations.html).

None of this has run against AWS: the settings are tested against a mocked provider, and the steps follow the documentation of RDS and the source of the provider. Run a first upgrade on staging before production needs one.

## Credentials

Terraform generates every credential of the services into Secrets Manager, and nothing of `dev-tools` reaches an environment. The prod profile of `app` refuses Valkey without TLS or a password and an HMAC key shorter than 32 characters, so the local values cannot start it.

| Credential | Secret | Replaced by raising |
|---|---|---|
| Database role passwords | `<env>/db/<role>` | `db_password_versions.<role>` |
| AUTH token of Valkey, `VALKEY_PASSWORD` | `<env>/valkey/auth-token` | `credential_versions.valkey_auth_token` |
| HMAC key of Throttle, `THROTTLE_IP_HMAC_KEY` | `<env>/app/throttle-ip-hmac-key` | `credential_versions.throttle_ip_hmac_key` |
| SMTP credentials of SES, `MAIL_USERNAME` and `MAIL_PASSWORD` | `<env>/mail/smtp`, keys `username` and `password` | `credential_versions.smtp` |
| Origin header of CloudFront, `X-Origin-Verify` | `<env>/edge/origin-header` | `credential_versions.origin_header` |
| TLS keys of PgBouncer, `app`, `ops` and the collector | `<env>/tls/<name>` | Nothing, a renewal of the certificate keeps the key, see below |

The passwords, the token and the HMAC key are write-only values, so they reach neither the plan, the state nor the repository. The origin header is written the same way, but CloudFront and the ALB keep it in their configuration, so Terraform reads it back and it lives in the encrypted state, marked sensitive in the plan. SES derives SMTP credentials only from the access key of an IAM user, which AWS cannot create write-only, so that key lives in the encrypted state like the keys of `modules/pki`. `ProductionDatabaseTest` runs the database images and connection settings against a Postgres that behaves like RDS, `ValkeyTlsTest` the client of `app` against a Valkey that serves TLS alone.

The logins of the two synthetic users are not generated: people write `<env>/release/smoke-login` of the release smoke test and `<env>/canary/login` of the canary, which Terraform creates empty, see [docs/release.md](../../docs/release.md#the-synthetic-tenant).

To replace a database password, raise its version and apply. Then run `owner` for `idp_owner` and `provisioner` or `role-passwords` for a runtime role, and redeploy PgBouncer and the services that use the role. Connections that PgBouncer opened before keep working until they close.

To replace another credential, raise its version, apply and redeploy the service that reads it:

- **Valkey token:** ElastiCache accepts the new token beside the previous one (`ROTATE`), so `app` keeps working while it redeploys. The previous token stays valid until it is removed, so once `app` runs on the new one, set the token of the secret alone: `aws elasticache modify-replication-group --replication-group-id <env> --auth-token-update-strategy SET --apply-immediately --cli-input-json file://token.json`, with `{"AuthToken": "<the value of <env>/valkey/auth-token>"}` in a file that is deleted afterwards. Terraform keeps `ROTATE` for the next replacement and sees no change.
- **HMAC key:** the counters start over, nothing else depends on the key.
- **SMTP credentials:** the old access key is deleted in the same apply, so redeploy `worker` right after it. Until then sends fail and the outbox retries them.
- **Origin header:** the listener takes the new value at once, while CloudFront needs some minutes to deploy it to every edge, and the ALB refuses the API and SAML with `403` meanwhile. Nothing redeploys, but replace it only after a leak and outside working hours.

The TLS keys and certificates have no version to raise. An apply in the last 60 days of a certificate issues it again for the same key. The alarm `internal-certificate-expiry` fires 30 days before the server certificate of `app` or `ops` ends. One apply issues all four, so the certificates of PgBouncer and the collector end with them, and every connection to those two fails then. Apply the environment, which issues new certificates in their last 60 days and redeploys PgBouncer and the collector, then run `Deploy` with `full`, since `app` and `ops` take theirs only with a release. The alarm returns to OK once the new tasks report.

## Platform KEK and erasure journal

The platform KEK lives in KMS as `alias/<env>-platform` and rotates every 365 days, as `AwsKeyManagementService` rotates the KEKs of tenants. `worker`, `ops` and `migrator` get its URI as `PLATFORM_KEK_URI`, and its key policy comes from `modules/iam`.

The erasure journal is the bucket `<env>-erasures-<account>` with versioning and Object Lock in COMPLIANCE mode, which `worker`, `migrator` and `recovery` get as `ERASURE_JOURNAL_BUCKET` and `ERASURE_JOURNAL_REGION`. Every version is locked for the backup retention of RDS plus 15 days, 45 in all, and the lifecycle removes it after that. The bucket policy refuses deletes to everybody, so no role can hide an entry behind a delete marker.

A KEK that a move to another KMS replaced opens the backups taken before the move, so `worker` keeps it for as long as the journal keeps an entry, `KMS_PREVIOUS_KEK_RETENTION`, 45 days. Both answer how long a restore may need what existed before it, and the tenant key under both KEKs is the same, so the longer wait discloses nothing new.

## TLS to Postgres

Every client verifies the server certificate and its name, `sslmode=verify-full`, and trusts one CA alone, never the public ones:

| Connection | Host | Trusted CA |
|---|---|---|
| `app`, `worker` and `ops` to PgBouncer | `pgbouncer.idp.internal` | The internal CA of `modules/pki` |
| PgBouncer to RDS | The RDS endpoint | The RDS roots of the region |
| `migrator`, the provisioner in `worker` and the bootstrap tasks to RDS | The RDS endpoint | The RDS root of `ca_cert_identifier` |

The JDBC URLs in the output `database` read the certificate from a variable: `DB_TLS_CA` for `DB_URL`, `PROVISIONER_DB_TLS_CA` for `PROVISIONER_DB_URL`. PgBouncer accepts only TLS clients, and RDS only TLS connections through `rds.force_ssl`.

The internal CA is a key in the Terraform state, which its own KMS key encrypts and only the `terraform` role reads. An apply in the last 60 days of a server certificate issues a new one, and the CA itself lives ten years.

## Timeouts to the database

A lost availability zone or a dead PgBouncer leaves connections that answer nothing, which TCP notices only after up to about 15 minutes. Every hop gives up sooner, so a query fails within seconds in `app` and `ops`, within 90 s in `worker`, and the next one works once the database is back:

| Where | Setting | `app` | `ops` | `worker` |
|---|---|---|---|---|
| Role in Postgres (`V1__platform.sql`) | `statement_timeout` | 5 s | 10 s | 60 s |
| Role in Postgres | `idle_in_transaction_session_timeout` | 10 s | 30 s | 60 s |
| JDBC (`application.yml`) | `connectTimeout` | 5 s | 5 s | 5 s |
| JDBC | `socketTimeout`, above the statement timeout | 10 s | 15 s | 90 s |
| Hikari (`application.yml`) | `connection-timeout`, `keepalive-time` | 5 s, 60 s | 5 s, 60 s | 5 s, 60 s |

PgBouncer, shared by all three (`infra/pgbouncer`, and `dev-tools/pgbouncer` locally):

| Setting | Value | Effect |
|---|---|---|
| `query_wait_timeout` | 10 s | A query waits this long for a server connection, so a short failover or switchover shows as latency rather than as an error |
| `server_connect_timeout` | 5 s | A login to Postgres that hangs is dropped |
| `tcp_keepalive`, `tcp_keepidle`, `tcp_keepintvl`, `tcp_keepcnt` | 1, 30 s, 10 s, 3 | An idle connection to a peer that is gone is closed about a minute later |
| `tcp_user_timeout` | 60 s | The same for a connection with a query or a check in flight, where no keepalive probe is sent and TCP would retransmit for about 15 minutes |

The clock of `socketTimeout` runs from the moment a query is sent, so it covers the wait in PgBouncer too: a query that waited there for most of `query_wait_timeout` has less than its `statement_timeout` left before the driver gives up.

Long work, such as an import, runs in `worker` in short transactions, and the API only registers the job. A request never gets a longer timeout for it.

`idp_owner` and `provisioner` have no timeout in Postgres, for migrations and the DDL of provisioning. The provisioner in `worker` has no pool, and its URL carries `connectTimeout=5&socketTimeout=300`, which covers the DDL of a new tenant and the wait for the schema lock during a release. `migrator` and the bootstrap tasks have no socket timeout.

## TLS to the services and the collector

`app` and `ops` serve both ports over TLS 1.2 or 1.3 with a certificate of the internal CA, `SERVER_TLS_CERT` with its key from the secret in `SERVER_TLS_KEY`, and the target groups and health checks of the ALBs speak HTTPS. The ALB checks the certificate of no target, which AWS does not offer, so the security groups keep everybody else off the ports. `prod` and `staging` refuse `SERVER_TLS_ENABLED=false`, which only the local environment and tests set.

The collector serves OTLP over HTTPS at `otel-collector.idp.internal:4318` with a certificate for that name. `app`, `worker`, `ops` and the CLI get it as `OTEL_EXPORTER_OTLP_ENDPOINT`, verify the name and trust only the internal CA in `OTLP_TLS_CA`, and their deployed profiles refuse an endpoint without either. A new certificate needs a redeploy of the service that serves it, the clients keep trusting the same CA. `docs/security/communications.md` lists every connection.

## Telemetry

The collector of `infra/otel-collector` runs as the ECS service `otel-collector` and writes through the interface endpoints `logs` and `xray`:

| Data | Store | Retention |
|---|---|---|
| Console of each task | `/<env>/<task>`, written by ECS | 90 days |
| OTLP lines | `/<env>/otlp` | 90 days |
| OTLP lines of `idp.security` | `/<env>/otlp/security` | A year |
| Metrics `idp.*` | CloudWatch metrics in the namespace `<env>`, from the EMF events in `/<env>/otlp/metrics` | 15 months, fixed by CloudWatch. The events 14 days |
| Spans | `aws/spans` through Transaction Search of X-Ray | 14 days |
| Console of the collector | `/<env>/otel-collector` | 90 days |
| Console of the canary | `/<env>/canary`, written by Lambda | 90 days |

The services may only write. Their task roles deny CloudWatch Logs, X-Ray and CloudWatch, and their execution roles deny reading, shortening and deleting lines, with the list of the output `log_tampering_actions`. The task role of the collector appends to its three groups, sends spans with `AWSXrayWriteOnlyPolicy` and denies the same list. Every log group has deletion protection, so only its retention removes a line, unless somebody with rights on the account turns the protection off, which CloudTrail records.

Only the on-call engineers read telemetry, through the policy of the output `telemetry.read_policy_arn`, which reads the groups of the environment, X-Ray and the metrics and writes nothing. Attach it to their permission set and to nothing else. Transaction Search is a setting of the account and region: a second environment in the same account would share `aws/spans`.

## Alarms

`modules/alarms` notifies the topic `<env>-alarms`, encrypted with a key of its own. Beside the account, its key and its policy name who publishes: CloudWatch alarms, the event subscription of RDS and a rule of EventBridge for AWS Health. ElastiCache publishes to no encrypted topic, so its events go to `<env>-valkey-events`, which has no key. The endpoints of `alarm_endpoints` subscribe to both, and to the topic in `us-east-1`, and each confirms every subscription once. Every alarm also notifies when it is back to OK.

| Alarm | Reads | Fires on |
|---|---|---|
| `unexpected-failures`, `backend-tls-failures`, `valkey-failures`, `failed-logins`, `login-budget-exhausted`, `outbox-lag`, `outbox-dead`, `certificate-expiry`, `internal-certificate-expiry` | The metrics `idp.*` of the namespace `<env>` | The alerts of `dev-tools/lgtm/alerts.yaml` with their thresholds, see `docs/security/logging.md` |
| `throttle-refusals` | A metric filter on `event=throttle.rejected` in `/<env>/otlp/security` | More than 300 in 5 minutes |
| `canary` | `Errors / Invocations` of the Lambda of the canary, only with `canary_enabled` | A failed run, or no run, in 2 of 3 periods of 5 minutes, critical |
| `elb-5xx`, `target-5xx` | `HTTPCode_ELB_5XX_Count` and `HTTPCode_Target_5XX_Count` of the public ALB | More than 10 in 5 minutes, critical |
| `app-no-healthy-target`, `ops-no-healthy-target` | `HealthyHostCount` of the target group of `app` and of `ops` | No healthy target, or no value, for 2 minutes; critical for `app`, a warning for `ops` |
| `app-unhealthy-target` | `UnHealthyHostCount` of the target group of `app` | An unhealthy target for 5 minutes |
| `worker-no-task`, `pgbouncer-no-task`, `otel-collector-no-task` | `RunningTaskCount` of Container Insights | No task, or no value, for 3 minutes, critical |
| `worker-below-desired`, `pgbouncer-below-desired`, `otel-collector-below-desired` | `RunningTaskCount` of Container Insights | Fewer tasks than the desired count for 5 minutes |
| `app-cpu`, `worker-cpu`, `ops-cpu`, `pgbouncer-cpu`, `otel-collector-cpu` | `CPUUtilization` of the ECS service | Above 80% for 15 minutes |
| `database-cpu` | `CPUUtilization` of RDS | Above 80% for 15 minutes |
| `database-free-storage` | `FreeStorageSpace` of RDS | Below 10 GiB, critical |
| `database-free-memory` | `FreeableMemory` of RDS | Below 512 MiB for 15 minutes |
| `database-connections` | `DatabaseConnections` of RDS | More than 720, see below |
| `valkey-001-engine-cpu`, `valkey-002-engine-cpu` | `EngineCPUUtilization` of each node of ElastiCache | Above 80% for 15 minutes |
| `valkey-001-memory`, `valkey-002-memory` | `DatabaseMemoryUsagePercentage` of each node | Above 80% for 15 minutes |
| `kms-decrypt` | The trail | `Decrypt` by any principal but the task roles of `app`, `worker` and `recovery` |
| `kms-key-deletion` | The trail | `ScheduleKeyDeletion` by any principal but the task roles of `worker` and `recovery` |
| `kms-key-policy` | The trail | `PutKeyPolicy` or `DisableKey` |
| `rds-snapshot-export` | The trail | A snapshot copied, shared or exported |
| `root-activity` | The trail | Any call of the root user |
| `iam-changes` | The trail | A change of an IAM policy or trust policy, a new access key or console password |
| `monitoring-changes` | The trail | A change of the trail, of a log group, its retention or deletion protection, or a deleted metric filter or alarm |
| `<env>-requests-per-address-blocked`, `<env>-app-requests-per-address-blocked` | `BlockedRequests` of the WAF in `us-east-1` | More than 300 blocked requests of a rule in 5 minutes |

The thresholds of the metrics are those of the local environment, and those of the ALB, ECS, RDS and ElastiCache are estimates, until a load test on staging measures normal traffic. The threshold of `database-connections` is the variable `db_connections_threshold` of each environment, 80% of `max_connections` of its instance class: 360 for the `db.t4g.medium` of staging, 720 for the `db.m7g.large` of production. A change of `db_instance_class` changes it too. A release watches the output `release_alarms`: the critical alarms on the metrics `idp.*`, `elb-5xx`, `target-5xx` and `app-no-healthy-target`. The last fires from the first apply until `app` first runs, and the first release only names it, since it fired before the release started. A service scaled to zero fires its alarms on healthy targets or on missing tasks. CloudWatch keeps the metrics of a web ACL of CloudFront in `us-east-1` alone, so their alarms live there and notify a second topic of the same name in that region.

Events reach the same endpoints as the alarms, as the JSON or the message of the service that sent them:

| Source | Topic | Events | What they mean |
|---|---|---|---|
| Event subscription `<env>-database` of RDS | `<env>-alarms` | `failover`, `failure`, `maintenance`, `low storage` of the instance | A failover drops every connection, and the services open new ones. A failure needs a person, who may have to restore, see `docs/security/restore-runbook.md`. Maintenance announces or reports work of RDS, which may restart the instance. Low storage comes before the disk is full |
| ElastiCache, `notification_topic_arn` | `<env>-valkey-events` | Every event of the replication group | A failover or a replaced node interrupts the throttle counters, and `valkey-failures` fires if calls fail. Scheduled node replacements and service updates are announced here |
| Rules `<env>-health` and, in `us-east-1`, `<env>-health-global` of EventBridge | `<env>-alarms` of the region of the rule | Every event of AWS Health for the account, `source` `aws.health` | An issue, a scheduled change or a notice of AWS. The rule in `us-east-1` hears of global services, CloudFront and the WAF among them |

No test against a mocked provider proves that an event arrives: a publisher that a policy refuses stays silent. After the first apply of staging, check each source. A reboot of RDS with failover sends an RDS event, and a test failover of ElastiCache an ElastiCache event. Nobody can send an event as `aws.health`, so for a moment change the pattern of each health rule to a source of your own, send one event with it, and apply again: the message arrives, and `FailedInvocations` of the rule stays empty. ElastiCache turns off a topic that it may not publish to, `describe-cache-clusters` shows the `TopicStatus`. The statement of `events.amazonaws.com` on the topics names the rule by `aws:SourceArn`. AWS has documented that a topic policy for EventBridge takes no `Condition`, so if the message of a rule does not arrive, remove that condition first. Until this check has passed, do not count on hearing of AWS Health.

The trail `<env>-management` records the management events of every region, the global ones of IAM and the reads of KMS included, into the bucket `<env>-trail-<account>` and the log group `/<env>/cloudtrail`, both for a year. CloudTrail delivers the first copy of management events for free, and the log group costs the ingestion of every event, most of them `Decrypt` of `app`. A call that an AWS service makes for a principal, such as Secrets Manager or S3 decrypting with their keys, carries `invokedBy` and stays out of `kms-decrypt`. The group has deletion protection, the role of the trail only appends to it and denies the list of `log_tampering_actions`, and the bucket refuses deletes to everybody, so only the retention removes an event. The trail checks its files with digests, `aws cloudtrail validate-logs` proves that none changed.

CloudTrail names the role of a task as the issuer of its session, so the alarms tell the services apart by `task_role_arns`. A tenant KEK appears at runtime and CloudTrail names no alias, so `kms-decrypt` watches every key: only the services decrypt directly, and the key policies deny the others anyway, so an alarm means an attempt or a changed policy.

## Canary

A release proves a login only while it runs, and no metric shows a path that is broken between CloudFront and `app`. `modules/canary` runs the Lambda `<env>-canary` on `nodejs24.x`, outside the VPC, so it signs in as a browser does, through CloudFront, the WAF, the ALB and `app`, and it fetches the login page as the release smoke test does, so a missing page fails it too. EventBridge Scheduler starts it every 5 minutes, and it signs in to the tenant of the release smoke test as a user of its own, with the User-Agent `idp-canary`, see [docs/release.md](../../docs/release.md#the-canary). A failed run throws and counts in `Errors`, and its log group `/<env>/canary` names the step that failed.

A run has 150 seconds, under the interval, and neither Lambda nor the Scheduler retries it or keeps its event longer than a minute, so runs do not overlap and a failure adds to the delay of the account once. No concurrency is reserved, which a new account cannot do. The role of the function reads `<env>/canary/login` and appends to its log group, and denies `log_tampering_actions`; the role of the schedule may only invoke the function.

`canary_enabled` is `false` until the user, the secret and the code exist: the schedule is disabled and there is no alarm. Terraform creates the function with `modules/canary/placeholder.zip`, whose handler only throws, and ignores its code afterwards, so a release ships it: after its smoke test it installs the packages of `infra/deploy/package.json` into a temporary copy, zips them with `canary.mjs` and what it imports and reads, calls `lambda update-function-code` and waits for `function-updated-v2`.

Lambda decrypts the environment variables of the function with its AWS managed key for the function's role. AWS does not document whether CloudTrail records that `Decrypt` with `invokedBy`, without which `kms-decrypt` fires on it. After enabling the canary on staging, check that `kms-decrypt` stays quiet through the first runs and a day after, and do not exempt the role before the event shows that it is needed.

## TLS to Valkey

ElastiCache accepts only TLS connections with the AUTH token, `transit_encryption_mode = "required"`. `app` connects to `VALKEY_URL`, a `rediss://` URL of the primary endpoint, verifies the certificate and its name, offers only TLS 1.2 and 1.3, and trusts only the certificates in `VALKEY_TLS_CA`: the roots of Amazon Trust Services, which `modules/valkey` downloads and checks on every plan. A `rediss://` URL without them does not start, and `verifyPeer` in the URL cannot turn the check off.
