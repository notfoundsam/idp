# Restoring the database from a backup

Use this after a restore of a snapshot or of a point in time. The restored database still holds every user erased and every tenant deleted after that moment. The erasure journal lives outside the database and lists them, and `migrator` applies them again before anything serves the data.

## 1. Stop everything that reads the data

Scale `app`, `worker` and `ops` to zero before the restore and keep them there until step 3 succeeds. In AWS their alarms fire while they are at zero: `<env>-app-no-healthy-target`, `<env>-worker-no-task` and, while requests still arrive, `<env>-elb-5xx` as critical, `<env>-ops-no-healthy-target` and `<env>-worker-below-desired` as warnings, `<env>-outbox-lag`, and, with `canary_enabled`, `<env>-canary`. They return to OK after step 4.

`app` would let an erased user log in, `worker` would send them mail from events in the restored outbox, and both would serve a deleted tenant whose schema came back. `ops` holds no customer data, but an operator action on a tenant that is about to go would be lost.

## 2. Restore the database

Restore as usual, in AWS as below. Do not touch the journal bucket: Object Lock keeps its entries for the retention period, and neither the task roles nor an operator can delete them. Only `worker` writes it and only the task `recovery` lists it.

In AWS a restore makes a new cluster without instances. It takes the names of the old one, which keep the settings of Terraform and the services valid, so the old one is renamed first and stays until the new one serves:

1. Rename the old cluster and its instances, and wait until all are `available` under the new names:
   ```bash
   aws rds modify-db-cluster --db-cluster-identifier idp-<env> --new-db-cluster-identifier idp-<env>-old --apply-immediately
   aws rds modify-db-instance --db-instance-identifier idp-<env>-1 --new-db-instance-identifier idp-<env>-old-1 --apply-immediately
   aws rds modify-db-instance --db-instance-identifier idp-<env>-2 --new-db-instance-identifier idp-<env>-old-2 --apply-immediately
   ```
2. Restore a point in time of the last 30 days. Name every setting, since a restore falls back to the defaults of the account for the security group, the parameters and the login through IAM. `aws rds describe-db-clusters` of the old cluster shows the values:
   ```bash
   aws rds restore-db-cluster-to-point-in-time --source-db-cluster-identifier idp-<env>-old --db-cluster-identifier idp-<env> \
     --restore-to-time <2026-12-26T18:00:00Z> --db-subnet-group-name idp-<env> --vpc-security-group-ids <sg of the database> \
     --db-cluster-parameter-group-name <group of the old cluster> --kms-key-id alias/idp-<env>-database \
     --enable-iam-database-authentication --enable-cloudwatch-logs-exports iam-db-auth-error --deletion-protection --copy-tags-to-snapshot
   aws rds wait db-cluster-available --db-cluster-identifier idp-<env>
   ```
   From a snapshot it is `restore-db-cluster-from-snapshot` with `--snapshot-identifier` and `--engine aurora-postgresql`, and the same settings.
3. Add the writer and the reader, `idp-<env>-1` and `idp-<env>-2`, with the class and the zones of the old ones:
   ```bash
   aws rds create-db-instance --db-cluster-identifier idp-<env> --db-instance-identifier idp-<env>-1 \
     --engine aurora-postgresql --db-instance-class <class> --availability-zone <zone> --no-auto-minor-version-upgrade
   ```
4. Apply the environment. `rds-db:connect` names the database by an ID that the new cluster does not share with the old one, so **no task can log in before this apply**. Read the plan first: it may change settings of the cluster and its instances, and replaces neither.

The roles, their membership in `rds_iam` and the data come from the backup, so the bootstrap does not run again. Delete the old cluster once step 4 below is done, with its deletion protection turned off first, and keep its final snapshot no longer than 30 days.

These commands follow the reference of the AWS CLI and have not run against AWS. Try them on staging before production needs them.

## 3. Apply the erasures again

The services a tenant connected hear of the erasures again within a day: the next night finds the accounts of users who are gone and deletes them. What the services learned after the backup was taken stays there. An account created since is found again by its address when its user comes back, and else its admin removes it in the service. A name or an address changed since is sent again when an admin asks for a sync of the service.

In a tenant with a user to erase, this also ends an import of users the backup left open, since its file may name them. The admin uploads it again.

Run `migrator` once with `REAPPLY_ERASURES=true`. In AWS that is the one-off task `recovery` from the output `one_off_tasks` of `infra/terraform`, which runs the image of `migrator` with these settings and a task role of its own: only that role may list the journal and destroy KEKs, and a release of `migrator` cannot. Elsewhere it needs, beside its usual settings:

| Setting | Value |
|---|---|
| `ERASURE_JOURNAL_BUCKET`, `ERASURE_JOURNAL_REGION` | The journal bucket, as `worker` has it |
| `KMS_NEW_KEYS`, `KMS_AWS_REGION` | As `worker` has them |
| `PLATFORM_KEK_URI`, `TENANTS_BASE_DOMAIN` | As `worker` has them |

While tenants move to another KMS, `worker` has the settings of both, and so does this task: a backup may name KEKs of either.

The task migrates as on a release, then reads the whole journal:

- A deleted tenant loses its KEKs, its schema and its role, and becomes `DELETED`. It does not come back as `ACTIVE`, whatever status the backup kept.
- An erased user of a remaining tenant goes with everything that hangs on the `users` row, their key in `user_keys` included. The rule that keeps the last admin does not hold the erasure back. The tenant journal records `user.erased` by the system.

Everything is safe to repeat. A user or tenant that the backup does not hold is skipped.

The log ends with `Erasures applied again: <n> tenants, <m> users`. Exit code `0` means done. Anything else means the journal or KMS could not be read: fix that and run the task again. Do not start `app` and `worker` before it exits with `0`.

## 4. Start the services

Start `worker`, `app` and `ops`, then check the dashboards and the dead events in the outbox.

The operators of `ops` and their passkeys come back as the backup held them: an operator removed or re-enrolled after that moment, or a passkey removed, is back. Compare `cli operators` with who should be an operator, and repeat each such change as an operator change in the UI of `ops`.

## What the journal can and cannot do

`worker` writes the journal. A user goes in when `worker` handles `user.erased`, usually within a second of the erasure. A tenant goes in before its KEK is destroyed, so a backup taken in the middle of offboarding still loses the tenant here.

An erasure from the last moments before the incident can miss the journal if `worker` had not handled its event yet. The restored database then holds that user with no trace of the request. Ask support for erasure requests from that window and repeat them.

Entries hold IDs alone, for example `users/<tenant-id>/<user-id>`. The journal must keep an entry for as long as a backup taken before it exists: 30 days of backups plus a margin. In AWS Object Lock keeps every entry for 45 days, then the lifecycle of the bucket removes it, see `infra/terraform/README.md`. An older entry is not needed, because every remaining backup was taken after it.

A deleted tenant needs no journal to stay unreadable: its data in every backup is encrypted under a destroyed KEK. AWS KMS waits 7 days before it deletes the key material. Never cancel a pending deletion of a tenant KEK, the journal will not destroy it again after a restore.

## Locally

The journal is a file in the `idp-erasures` volume, apart from the database.

```bash
docker compose run --rm -e REAPPLY_ERASURES=true migrator
```
