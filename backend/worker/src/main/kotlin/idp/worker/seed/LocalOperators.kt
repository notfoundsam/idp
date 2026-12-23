package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.TenancyService
import java.time.Duration
import java.time.Instant

internal val LOCAL_AUTHOR = Actor.Operator("local-seed")
internal val LOCAL_APPROVER = Actor.Operator("local-seed-approver")
internal const val LOCAL_REQUIRED_APPROVALS = 1

/** The local approver is no operator of `operators`, so nothing can void its approvals. */
internal val EVERY_APPROVAL_COUNTS: (String, Instant) -> Boolean = { _, _ -> true }

/**
 * How the local `worker` counts the approvals of a re-invite it applies: by the rule of `operators`, and those of [LOCAL_APPROVER],
 * which stands in for a second operator, besides.
 */
internal fun localApprovalCounts(operators: OperatorsService): (String, Instant) -> Boolean =
    { name, approvedAt -> name == LOCAL_APPROVER.name || operators.countsApproval(name, approvedAt) }

/** A deployed profile beside the local one still keeps the local one-off runs out. */
internal const val LOCAL_ONLY = "local & !prod & !staging"

/**
 * `worker_runtime` may not decide requests, so the local operators of `ops` write through the provisioner, which owns the tables. A
 * re-invite they approve waits [changeDelay], as one of `ops` does.
 */
internal fun localOperatorTenancy(
    platform: PlatformTransaction,
    kms: KeyManagementService,
    platformKekUri: String,
    baseDomain: String,
    changeDelay: Duration,
) = TenancyService(
    platform,
    OperatorAuditService(platform),
    OutboxPublisher(),
    FieldCipher.platform(kms, platformKekUri),
    baseDomain,
    changeDelay = changeDelay,
)
