package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.adapter.KeyManagementSettings
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantRequestView
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.io.PrintStream
import java.util.UUID

const val APPROVE_LOCAL = "approve-local"

internal val LOCAL_AUTHOR = Actor.Operator("local-seed")
internal val LOCAL_APPROVER = Actor.Operator("local-seed-approver")
internal const val LOCAL_REQUIRED_APPROVALS = 1

private const val PENDING = "PENDING"
private const val SUCCESS = 0
private const val REFUSED = 1
private const val NOT_LOCAL = 2

/** A deployed profile beside the local one still keeps it out. */
private const val LOCAL_ONLY = "local & !prod & !staging"

/** `worker_runtime` may not write requests, so the local operators of `ops` write through the provisioner, which owns the tables. */
internal fun localOperatorTenancy(
    platform: PlatformTransaction,
    kms: KeyManagementService,
    platformKekUri: String,
    baseDomain: String,
) = TenancyService(platform, OperatorAuditService(platform), OutboxPublisher(), FieldCipher.platform(kms, platformKekUri), baseDomain)

/**
 * The second operator of local scripts, who has no browser to log in to `ops` with: it approves every pending request as
 * `local-seed-approver`, like [LocalSeed] does, oldest first within each hundred the list returns. It rejects a request it may not
 * apply, so one that never can, such as a re-invite to a tenant offboarded since, stops no later run. The CLI never approves, and no
 * deployed profile has this.
 */
class LocalApprover(
    private val tenancy: TenancyService,
    private val out: PrintStream = System.out,
    private val err: PrintStream = System.err,
) {
    fun run(): Int {
        val seen = mutableSetOf<UUID>()
        var refused = 0
        while (true) {
            val batch = tenancy.requests(PENDING).filter { seen.add(it.id) }.reversed()
            if (batch.isEmpty()) break
            for (request in batch) {
                if (!approve(request)) refused++
            }
        }
        return if (refused == 0) SUCCESS else REFUSED
    }

    private fun approve(request: TenantRequestView): Boolean =
        try {
            tenancy.approveRequest(request.id, LOCAL_APPROVER, LOCAL_REQUIRED_APPROVALS)
            out.println("approved ${request.kind} ${request.id}")
            true
        } catch (failure: RuntimeException) {
            if (!failure.isRefusal()) throw failure
            err.println("refused ${request.kind} ${request.id}: ${failure.javaClass.simpleName}")
            reject(request, failure)
            false
        }

    /** A request it cannot reject either, such as its own, stays pending and is skipped for the rest of the run. */
    private fun reject(
        request: TenantRequestView,
        failure: RuntimeException,
    ) {
        try {
            tenancy.rejectRequest(request.id, "The local approver could not apply it: ${failure.javaClass.simpleName}", LOCAL_APPROVER)
        } catch (again: RuntimeException) {
            if (!again.isRefusal()) throw again
        }
    }

    /** Exception texts can carry personal data, so the output names the type alone. */
    private fun RuntimeException.isRefusal() = this is DomainRuleViolation || this is NotFound || this is VersionConflictException
}

/** The only source of the one-off run, outside the scan of `WorkerApplication`: it starts neither the outbox, the jobs nor the seed. */
class LocalApproval {
    @Bean
    @Profile(LOCAL_ONLY)
    fun localApprover(
        @Value("\${idp.provisioner.url}") url: String,
        @Value("\${idp.provisioner.username}") username: String,
        @Value("\${idp.provisioner.password}") password: String,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
        @Value("\${idp.kms.platform-kek-uri}") platformKekUri: String,
        @Value("\${idp.kms.new-keys}") newKeys: String,
        @Value("\${idp.kms.openbao.address}") openBaoAddress: String,
        @Value("\${idp.kms.openbao.token}") openBaoToken: String,
        @Value("\${idp.kms.aws.region}") awsRegion: String,
        @Value("\${idp.kms.aws.key-policy}") awsKeyPolicy: String,
    ): LocalApprover {
        val kms = KeyManagementSettings(newKeys, openBaoAddress, openBaoToken, awsRegion, awsKeyPolicy).service()
        val platform = PlatformTransaction(DriverManagerDataSource(url, username, password))
        return LocalApprover(localOperatorTenancy(platform, kms, platformKekUri, baseDomain))
    }
}

fun runLocalApproval(
    vararg settings: String,
    err: PrintStream = System.err,
): Int =
    SpringApplicationBuilder(LocalApproval::class.java)
        .web(WebApplicationType.NONE)
        .run(*settings)
        .use { context ->
            val approver = context.getBeanProvider(LocalApprover::class.java).ifAvailable
            if (approver == null) {
                err.println("refused: $APPROVE_LOCAL runs only in the local profile")
                NOT_LOCAL
            } else {
                approver.run()
            }
        }
