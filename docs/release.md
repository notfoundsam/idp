# Release and rollback

How people release, check and roll back an environment. What the workflows do step by step and which rights they hold is in the section Releases of [infra/terraform/README.md](../infra/terraform/README.md#releases), why releases stay compatible in [ADR-007](adr/007-release-compatibility.md), and how releases fit the infrastructure in [ADR-009](adr/009-aws-infrastructure.md). The time frames that stop a release are in [dependencies.md](security/dependencies.md).

## A release

Run the workflow `Deploy` for the environment from `main`: the workflow refuses any other ref, and so does the environment. A reviewer of the GitHub environment `<env>` approves the run. The inputs:

- `full` releases both sides whatever changed, also to roll out what an apply of Terraform registered.
- `skip-smoke` only for the first release of an environment, which has no synthetic tenant yet. The plan refuses it later.
- `min-client-version` before a contract step, see ADR-007. Empty keeps the minimum that runs.

No release and no rollback runs while Postgres is being upgraded, see [Upgrading Postgres](../infra/terraform/README.md#upgrading-postgres).

The release stops before anything moves when a dependency comes from another registry, when a vulnerability or an update is past its time frame, or when the plan refuses the inputs. After the services moved, a failed step rolls the release back by itself: the smoke test, a critical alarm on the metrics of the services, on the 5xx answers of the public ALB or on the healthy targets of `app` (`modules/alarms` output `release_alarms`) that goes to ALARM between the start of the rollout and five minutes after the smoke test, a service that does not get healthy, or `migrator`. Once the smoke test passed and the release is verified, it ships the code of [the canary](#the-canary) as its last step, which rolls nothing back when it fails. `migrator` also refuses a contract step, a migration whose first line is `-- contract of V<n>: ...`, while V<n> is not yet applied to a schema that has data: release the expand step first, then the contract step. The summary of the run shows the plan, and the artifact `sbom-<env>-<version>` holds the SBOMs and what Trivy found in them for 90 days.

| The run stopped at | Then |
|---|---|
| Registries | Remove the repository or the registry that the step names, see [dependencies.md](security/dependencies.md#registries) |
| Vulnerabilities | Update the component, or record an acceptance with a reason, see [dependencies.md](security/dependencies.md#vulnerabilities) |
| Updates | Merge the pull request of Dependabot, or close it with the reason in a comment. When Dependabot has been silent for 60 days, read its log under Insights, Dependency graph, Dependabot |
| KMS check | KMS refuses the platform KEK to the CLI: fix the key policy or the network before releasing again |
| Smoke SSO | The run names the check that failed. A `410` after the password or the code can be the delay of the synthetic user after failed attempts, which ends within 15 minutes |
| Alarms | Look at the alarm in CloudWatch: the release is rolled back, and so is what made it fire unless the cause lies elsewhere. A watched alarm that already fired before the rollout is named as a warning and does not stop the release, nor does any alarm outside `release_alarms`, critical ones such as the canary and the no-task alarms included. Those notify the on-call engineers |
| Canary | The release is live and stays. The function may run the code of an earlier release, or only throws if none shipped it: fix what the step names and run `Deploy` with `full` |

## Rollback

A failed release rolls back by itself. To leave a release that went out, run the workflow `Rollback` for the environment from `main`: each run goes one release further back, first the pages, then the revision each service ran before, then the one-off tasks with its images. Migrations stay, since expand is compatible with the old code. The pages of `ops` live in `ops.jar`, not in S3, so they go back with the revision of `ops`. The canary keeps its code.

## The synthetic tenant

The smoke test signs in as a user of the tenant `release-smoke` through the test SP of `infra/deploy/smoke-sp-metadata.xml`. That SP holds no key: the script sends its AuthnRequest unsigned by HTTP-Redirect, fetches the login page, walks the flow API as that page does with the password and a TOTP code, and checks the form the IdP hands back as an SP would: the signature with a certificate of the published metadata, the Audience, Destination, Recipient, InResponseTo, the times and the MFA context. Its ACS lies under `.invalid`, so the assertion never leaves the runner. It also checks that the API answers with `X-App-Version` of the release.

Set the tenant up once per environment, after the first release with `skip-smoke`:

1. Request it with the CLI, as in the section Services of [infra/terraform/README.md](../infra/terraform/README.md#services), on the plan `HUB` with its own subdomain and a mailbox of the team as contact: `cli request-tenant "Release smoke test" <mailbox> HUB --subdomain release-smoke`. `FREE` registers no SP, invites nobody and assigns nobody, and only `HUB` or a grant of `CUSTOM_SUBDOMAIN` lets a tenant choose its subdomain. Approvers among the other operators approve the printed request in the UI of `ops`, as many as `ops_required_approvals` says, since the CLI never approves. Both the request and the approvals work only inside `ops_working_hours`, outside them `ops` refuses with `outside_working_hours` and names the next opening; "Approving a request" in [dev-tools/README.md](../dev-tools/README.md#approving-a-request) shows how. `cli request <request-id>` then names the tenant, and `cli tenant <tenant-id>` says `ACTIVE` once `worker` has provisioned it. The tenant lives at `release-smoke.<domain>`, the host that `modules/release` hands the release.
2. Accept the invitation of the first admin from the mailbox, set a password and TOTP. The login of the admin goes to the password manager of the team, never to the secret below.
3. In the console of the tenant, register the SP from `infra/deploy/smoke-sp-metadata.xml` with the name `Release smoke test` and leave its settings as they come: RSA-PSS, a signed assertion, a persistent NameID and no attributes.
4. Invite a user with the role `User` at another address of the mailbox, accept the invitation, set a password and TOTP, and note the secret the page shows. Keep the recovery codes in the password manager of the team.
5. As the admin, assign that user to the SP.
6. Write the login of the user into the secret of the output `smoke_login_secret` of the environment:

   ```bash
   aws secretsmanager put-secret-value --secret-id <smoke_login_secret> \
     --secret-string '{"login":"<address>","password":"<password>","totpSecret":"<base32 secret>"}'
   ```

7. Run `Deploy` with `full`. Its smoke test signs in once.

The role `deploy` reads that secret alone and changes nothing in it. A changed password or TOTP of the user goes into the secret before the next release. Every failed smoke test counts as a failed login of the user, so after a few of them the delay of the account runs, at most 15 minutes.

Locally `make release-smoke` sets up the same tenant on `release-smoke.idp.test` with the operator CLI, the local approver of `worker` and the API, and writes the login to `dev-tools/release-smoke/login.json`. `make smoke-sso` then runs the smoke test against it, see [dev-tools/README.md](../dev-tools/README.md#release-smoke-test).

## The canary

Every 5 minutes the Lambda of `modules/canary` signs in to the tenant `release-smoke` as the smoke test does, without the check of `X-App-Version`, see [Canary](../infra/terraform/README.md#canary). It signs in as a user of its own: a TOTP code counts once and a failed login delays the account, so a shared user would make the canary and a release fail each other.

Set it up once per environment, after the synthetic tenant:

1. As the admin of `release-smoke`, invite a second user with the role `User` at another address of the mailbox, accept the invitation, set a password and TOTP, and note the secret the page shows. Keep the recovery codes in the password manager of the team.
2. Assign that user to the SP `Release smoke test`.
3. Write its login into the secret of the output `canary_login_secret` of the environment:

   ```bash
   aws secretsmanager put-secret-value --secret-id <canary_login_secret> \
     --secret-string '{"login":"<address>","password":"<password>","totpSecret":"<base32 secret>"}'
   ```

4. After a release has shipped the code of the canary, set `canary_enabled = true` in `terraform.tfvars` and apply. Until then the function only throws. A release ships it once its smoke test passed, the one of step 7 of the synthetic tenant included. A change to `infra/deploy` alone rolls nothing out, so a change to the canary ships with the next release, or at once with the input `full`.

A changed password or TOTP of the user goes into the secret right away, or the canary fails and its account is delayed, for at most 15 minutes after the secret is right again.

The canary makes 288 logins a day, each from a browser that is new to the IdP and never logs out:

- **Sessions:** a user keeps at most 10, a further login ends the one seen longest ago, and `worker` removes ended and timed out sessions every hour, so only a couple of dozen rows exist at a time.
- **Trusted devices:** a user keeps at most 20, and each login beyond removes the oldest row.
- **Flows and SAML requests** expire, and `worker` removes them every hour.
- **Journal:** each run adds `login.succeeded`, `session.opened` and `sp.login` to the journal of `release-smoke`, about 860 records a day, and nothing removes them, since a journal only grows.

## Why the smoke test has packages

XML signatures need XML canonicalization, which Node does not have. The smoke test verifies with `xml-crypto` and parses with `@xmldom/xmldom`, both pinned exactly in `infra/deploy/package.json` with a lockfile of their own, so the release scripts bring no package into the pages and the pages none into the release. `xml-crypto` is what node-saml verifies with, and it rejects a document that repeats an ID. The script refuses a document type, checks the profile of the signature before it verifies, and reads the assertion only from the canonical form that the signature covers. A test against a Response that the local IdP signed with OpenSAML proves that the two agree.
