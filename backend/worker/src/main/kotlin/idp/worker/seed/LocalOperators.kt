package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.TenancyService
import java.time.Instant

internal val LOCAL_AUTHOR = Actor.Operator("local-seed")
internal val LOCAL_APPROVER = Actor.Operator("local-seed-approver")
internal const val LOCAL_REQUIRED_APPROVALS = 1

/** The local approver is no operator of `operators`, so nothing can void its approvals. */
internal val EVERY_APPROVAL_COUNTS: (String, Instant) -> Boolean = { _, _ -> true }

/** A deployed profile beside the local one still keeps the local one-off runs out. */
internal const val LOCAL_ONLY = "local & !prod & !staging"

/** `worker_runtime` may not write requests, so the local operators of `ops` write through the provisioner, which owns the tables. */
internal fun localOperatorTenancy(
    platform: PlatformTransaction,
    kms: KeyManagementService,
    platformKekUri: String,
    baseDomain: String,
) = TenancyService(platform, OperatorAuditService(platform), OutboxPublisher(), FieldCipher.platform(kms, platformKekUri), baseDomain)
