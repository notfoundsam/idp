# Cryptographic inventory

Every key, algorithm and certificate the IdP uses, what each may protect, and how each is created, rotated and destroyed. The lifecycle follows NIST SP 800-57 Part 1. A change that adds a key or an algorithm adds its row here in the same pull request.

## Key policy

- **One purpose per key.** A key protects one kind of data. Where one secret serves several purposes, each purpose takes its own HKDF-SHA-256 output with the purpose and the tenant in the info, so the secret itself encrypts nothing.
- **Generation.** Keys of the application come from `SecureRandom`, KEKs from the KMS. No key is derived from a password or a UUID.
- **Storage.** A KEK never leaves the KMS: AWS KMS keys live in its HSMs, OpenBao transit keys are created without `exportable`. Every other key is stored only wrapped by the key above it, and unwrapped only in memory for at most the cache TTL of `KeyHierarchy`, 5 minutes.
- **Access.** `app`, `worker` and the recovery run of `migrator` after a restore may call `Decrypt` on tenant KEKs, and only `worker` and the recovery run may delete one. `ops` and the CLI may only `Encrypt` with the platform KEK, which only `worker` decrypts. Only `worker` signs with the signing keys of the IdP, and `app` reads their public halves. Each service has an IAM role or OpenBao token of its own. In AWS the key policies deny everybody else these calls, see `infra/terraform/README.md`, section Rights in AWS.
- **Cryptoperiod.** A KEK gets a new version every year. The application keys below the KEK live as long as their owner: rotating the tenant key is outside the first version, see [key-compromise-runbook.md](key-compromise-runbook.md).
- **Destruction.** Destroying a key is how data is erased: a user key goes with the user, the tenant KEKs with the tenant. AWS KMS waits 7 days before it deletes key material.
- **Compromise.** See [key-compromise-runbook.md](key-compromise-runbook.md).

## Keys

| Key | Algorithm | Protects | Lives in | Created | Rotated | Destroyed |
|---|---|---|---|---|---|---|
| Tenant KEK | AES-256-GCM (AWS `SYMMETRIC_DEFAULT`, OpenBao `aes256-gcm96`) | The tenant key | KMS, URI in `platform.tenants.kek_uri` | By `worker` while provisioning, in AWS as a multi-Region key without a replica and with the key policy `KMS_AWS_KEY_POLICY` | By the KMS every 365 days, old versions keep decrypting. Moved to another KMS by `KekMoveJob` | With the tenant at offboarding. A KEK left by a move goes after `KMS_PREVIOUS_KEK_RETENTION`, 45 days in AWS |
| Platform KEK | Same | Contacts of tenant requests, with the column `tenant_requests.contact_ciphertext` and the request ID in the associated data | KMS, `alias/<env>-platform`, `PLATFORM_KEK_URI` | By `modules/keys` as a multi-Region key without a replica and with the key policy of `modules/iam`, locally by `dev-tools/openbao/init.sh` | By the KMS every 365 days, `rotation_period_in_days` as for tenant KEKs | Never while the platform runs |
| Tenant key | 256 random bits | Nothing directly. HKDF-SHA-256 derives the keys below from it | `tenant_keys`, wrapped by the tenant KEK | At provisioning | Not in the first version. `tenant_keys.version` and the Tink key ID leave room for a second version | With the tenant KEK |
| User keys wrapping key | AES-256-GCM, derived from the tenant key | User keys, with the tenant and user in the associated data | Memory only | On use | With the tenant key | With the tenant key |
| User key | Tink AES-256-GCM keyset | Personal data of the user, their TOTP secret, IP and User-Agent of their sessions, IP and details of audit records they made | `user_keys`, wrapped by the key above | When the user is created | Not in the first version | With the user at erasure |
| Flow key | AES-256-GCM, derived from the tenant key | The login typed into a flow, the stored AuthnRequest and its RelayState, with the row ID in the associated data | Memory only | On use | With the tenant key | With the tenant key. The data expires with the flow |
| Audit key | AES-256-GCM, derived from the tenant key | IP and details of audit records by `System` and anonymous actors | Memory only | On use | With the tenant key | With the tenant key |
| Blind index key | HMAC-SHA-256, derived from the tenant key | Lookup of a user by email, by username and by the external ID of the directory, told apart by a prefix | Memory only | On use | Not in the first version: the index is computed again from the decrypted values | With the tenant key |
| Throttle key | HMAC-SHA-256, keyed by 64 random letters and digits | Client IPs and the token hashes of known devices in Valkey counter names. The two inputs are told apart by a prefix, `<tenant>/` and `<tenant>/device/`, not by HKDF, because both only name counters | Secrets Manager `<env>/app/throttle-ip-hmac-key`, write-only for Terraform, `THROTTLE_IP_HMAC_KEY` of `app` | By `modules/keys`. The prod profile refuses a key under 32 characters | By raising `credential_versions.throttle_ip_hmac_key`. Counters start over, nothing else depends on it | With the next version |
| SAML signing key wrapping key | AES-256-GCM, derived from the tenant key | SAML signing keys, with the key ID in the associated data | Memory only | On use | With the tenant key | With the tenant key |
| User import key | AES-256-GCM, derived from the tenant key | The file of a user import and its report, with the import ID in the associated data | Memory only | On use | With the tenant key | With the tenant key. The file goes when the import ends, at the latest a day after its last step |
| Outbound key | AES-256-GCM, derived from the tenant key | The token of a service with the ID of its Service Provider, and the ID of an account in it with the ID of the user, in the associated data | Memory only | On use | With the tenant key | With the tenant key. The token goes with the connection, the ID of the account of an erased user once the service deleted it, after 30 days at the latest |
| Database storage key | AWS KMS `SYMMETRIC_DEFAULT` | Storage of Aurora, its snapshots and backups, Performance Insights | KMS, `alias/<env>-database` | By Terraform with the cluster, which cannot be encrypted later | By the KMS every 365 days | Never while the platform runs |
| Terraform state key | AWS KMS `SYMMETRIC_DEFAULT` | The state of the environment, the keys of `modules/pki` included | KMS, `alias/<env>-terraform-state` | By `infra/terraform/bootstrap` | By the KMS every 365 days | Never while the environment exists |
| Internal CA key | ECDSA P-384 | Signs the server certificates of internal hosts | The Terraform state only | By `modules/pki` | With the CA after ten years | With the environment |
| Server keys of `app` and `ops` | ECDSA P-256 | TLS of both ports towards their ALBs | Memory only, one for each start | On start, by `ServerKey` | With every start | When the task stops |
| TLS key of the collector | ECDSA P-256, PKCS#8 | TLS of the collector towards the services | Secrets Manager `<env>/tls/otel-collector` and the Terraform state | By `modules/pki` | By the renewal of its certificate, within a year | With the environment |
| Database login tokens | A request signed with SigV4 by the temporary credentials of the task role, for one host, port and role | The login of every task to Postgres, which `rds-db:connect` allows for its own roles alone | Memory only, one for each new connection | On use, by the AWS SDK in the task | Lives 15 minutes, checked only at the login | On expiry |
| Valkey AUTH token | 64 random letters and digits | Access of `app` to ElastiCache | Secrets Manager `<env>/valkey/auth-token`, write-only for Terraform, `VALKEY_PASSWORD` of `app` | By `modules/keys` | By raising `credential_versions.valkey_auth_token`. ElastiCache accepts the previous token beside it until a person sets the new one alone, see `infra/terraform/README.md` | By that `SET` once `app` runs on the new token |
| Logins of the synthetic users | A password and a TOTP secret each | Sign-in of the release smoke test and of the canary to the tenant `release-smoke` | Secrets Manager `<env>/release/smoke-login` and `<env>/canary/login`, which Terraform creates empty | By a person, see [release.md](../release.md#the-synthetic-tenant) | By a change of the password or TOTP of the user, written into the secret | With the environment |
| SAML signing keys | RSA-3072, PKCS#8 | Responses of a tenant. Signatures use RSA-PSS with SHA-256, or `rsa-sha256` where an SP is set to it, never SHA-1 | `saml_signing_keys`, wrapped by the key above | By `worker` while provisioning | By the tenant admin: a new key is published in metadata first and signs once the rotation completes, the old one is deleted then | With the tenant KEK, a rotated key when the rotation completes |
| Signing keys of the IdP | ECDSA P-256 | The tokens `worker` calls the SCIM API of our products with, and nothing else | KMS, `alias/<env>-signing-<number>`, `SIGNING_KEY_URIS` of `app` and `worker`. The public halves at `/api/product/keys` of every tenant | By `modules/keys` as multi-Region keys without a replica and with the key policy of `modules/iam`, locally by `dev-tools/openbao/init.sh` | By a person, see [below](#rotating-a-signing-key-of-the-idp). The KMS rotates no asymmetric key | 30 days after it left the list |
| Keys of products | ECDSA P-256, at most two per product | The tokens the backend of a product calls the API with, and nothing else | The public half in `platform.catalog_product_keys`. The private half with the product, never here, see [product-api.md](../product-api.md) | By the product, registered by a catalog change | By adding the new key and revoking the old one | Revoked at once by any operator, out of the cache of `app` within 30 seconds |

## Other algorithms

| Use | Algorithm | Where |
|---|---|---|
| Passwords | Argon2id `m=19 MiB, t=2, p=1`, 16-byte salt, parameters stored with the hash | `PasswordHasher` |
| Session, device, invitation, reset and email change tokens | 256 random bits, stored as SHA-256. A device token lives 90 days after the last login with MFA or a passkey, at most 20 per user | `SsoSession`, `DeviceToken`, `OneTimeToken` |
| Tokens of a directory | 256 random bits, stored as SHA-256, for at most 365 days | `DirectoryTokenService` |
| Recovery codes | 128 random bits, stored as SHA-256 | `RecoveryCode` |
| Operator enrolment tokens | 256 random bits from `SecureRandom`, stored as SHA-256, refused after the invitation ends, 72 hours, and deleted with every other token of the operator by the enrolment, a re-enrolment or the removal | `OperatorsService.issueEnrolment` |
| WebAuthn challenges of `ops` | 256 random bits, kept in the HTTP session for 5 minutes and taken once | `OperatorsService`, `OpsSessions` |
| CSRF token | HMAC-SHA-256 keyed by the session token | `CsrfCookie` |
| TOTP | HMAC-SHA-1 with a 160-bit secret, an ASVS exception | `TotpCredential` |
| Passkey signatures | Verification of ES256, EdDSA and RS256, for users of a tenant and for operators of `ops`, whose relying party is `ops.<domain>`. Operator passkeys are discoverable, with user verification and no attestation | `PasskeyVerifier` of `shared-kernel` |
| Tokens of products | Verification of ES256 alone, by a key of the catalog, through Nimbus JOSE + JWT | `ProductTokens` |
| Tokens for products | `ES256`, signed in the KMS. `r` and `s` are taken out of the DER that AWS answers | `SigningKeys`, `AwsPlatformSigner`, `OpenBaoPlatformSigner` |
| SAML signatures | RSA-PSS with SHA-256 by default, `rsa-sha256` per SP, SHA-256 digests, exclusive C14N, through OpenSAML and Apache Santuario | `SignatureAlgorithm` |
| Field encryption | AES-256-GCM through Tink, the field and the row in the associated data. The field names, the HKDF info and purposes and the key version are part of what is stored, so `FieldNamesTest` of each context and `KnownAnswerTest` pin them | `FieldCipher` |
| Transport | TLS 1.2 or 1.3. A client of an internal service checks the name and trusts one CA alone | Every connection, see [data-protection.md](data-protection.md) and `infra/terraform/README.md` |

## Certificates

| Certificate | Issuer | Where | Renewal |
|---|---|---|---|
| Public TLS of the product domain | ACM | CloudFront and ALB (task 40) | Automatic in ACM |
| Internal CA | Self-signed, valid ten years | `modules/pki`. The services trust it alone for the collector, through `OTLP_TLS_CA` | A new CA before the old one expires: issue, roll out the new trust, then the new certificates |
| Server certificates of `app` and `ops` | Self-signed, valid ten years | Both ports of each service. The ALBs verify none ([ADR-016](../adr/016-tls-behind-the-load-balancers.md)) | With every start |
| Server certificate of the collector | The internal CA, for `otel-collector.idp.internal`, valid one year | The collector | By the first apply in its last 60 days, for a new key, which redeploys the collector. The alarm `collector-certificate-expiry` fires 30 days before the end |
| RDS server certificate | The RDS CA of `ca_cert_identifier` | RDS. Every client of Postgres trusts only that root of the region | By RDS. A change of CA changes the pinned root with it |
| ElastiCache server certificate | Amazon, under the roots of Amazon Trust Services | Valkey. `app` trusts only those roots, through `VALKEY_TLS_CA`, and checks the name of the endpoint | By ElastiCache |
| SAML signing certificate of a tenant | Self-signed with `SHA256withRSA` for the tenant host, valid 5 years. SPs pin it from metadata, so its own signature and dates carry no trust | `saml_signing_keys.certificate`, published at `/saml/metadata` | With its key by a rotation |
| SAML certificates of Service Providers | The SP | `service_providers.signing_certificates`, from uploaded metadata | The tenant admin uploads new metadata |

## Rotating a KEK

The KMS rotates a KEK by itself: AWS KMS through `EnableKeyRotation` with 365 days, OpenBao through `auto_rotate_period` of `8760h`. Both adapters set it when they create a key. The URI stays, the tenant key stays wrapped as it is, and old versions keep decrypting, so nothing is wrapped or encrypted again.

## Rotating a signing key of the IdP

A URI names one key for good, so a rotation is another key. Once a year, and at once when somebody else could sign:

1. Add a number at the end of `signing_keys` in the variables of the environment, such as `["1", "2"]`, apply, and release `app` and `worker`. Both keys are published, the first still signs.
2. Wait until every task of `app` is replaced and 5 minutes more, the time a product keeps the keys.
3. Put the new one first, `["2", "1"]`, apply and release. From here on it signs.
4. After 10 minutes take the old one out, `["2"]`, apply and release. The KMS deletes it 30 days later, and until then `CancelKeyDeletion` brings it back.

When the right to sign was in the wrong hands, close that path first: put back the output `signing_key_policy` of `infra/terraform`. Then do the steps without the wait of the second. A product that has not read the new key yet answers `401` for up to 30 seconds, and the sync goes on after a minute. A token signed before lives 5 minutes.

A move to another KMS is the same, with keys of both in the list: both adapters have to be configured until the old one left it.

## Moving tenants to another KMS

1. Configure the new adapter beside the old one in `app`, `worker` and the recovery run of `migrator`, and point `KMS_NEW_KEYS` of `worker` at it. Both adapters must stay configured until the last previous KEK is destroyed.
2. `KekMoveJob` runs every hour. For every active or suspended tenant whose KEK is in another KMS it creates a KEK in the new one, stores it as `kek_uri` with the old one as `previous_kek_uri`, wraps the tenant key with the new KEK and records `tenant.kek_replaced` in the tenant's journal. Nothing under the tenant key changes.
3. A context made before the move carries the old URI. When that URI fails, `KeyHierarchy` reads both KEKs from `platform.tenants` once and tries the other one.
4. The previous KEK still opens backups taken before the move. `PreviousKekJob` destroys it after `idp.kms.previous-kek-retention` from `KMS_PREVIOUS_KEK_RETENTION`: 35 days by default, as backups live 30, and in AWS 45, as long as the erasure journal keeps an entry. It records `tenant.previous_kek_destroyed`.
5. Offboarding and a restore destroy both KEKs of a tenant.
6. The platform KEK does not move with the tenants: `worker`, `ops`, the CLI and the recovery run each know one URI, `PLATFORM_KEK_URI`, and a contact sealed under it names no KEK. Its data lives briefly, the contact of a creation request until the tenant is active and that of a re-invite request until `worker` sends the invitation, and `ops` erases the contact of a rejected or cancelled request with the decision. Create the platform KEK in the new KMS, let the operators decide the pending requests and request nothing until the switch, wait until no row of `platform.tenant_requests` holds a `contact_ciphertext`, then release the new URI to all four at once. A contact sealed under the old KEK after that cannot be read.

## Replacing an algorithm

1. Add the new algorithm next to the old one. Tink keysets hold several keys with key IDs in the ciphertext prefix, so new data uses the new primary key while old data still decrypts. Password hashes store their parameters and are upgraded at the next login.
2. Make the new algorithm primary in one release, without removing the old one, so a rollback still reads new data.
3. Encrypt or hash existing data again where it outlives the change: user keysets by a job like `KekMoveJob`, passwords at login, tokens and flows by expiry.
4. Remove the old algorithm once no stored data uses it, and update this document.
