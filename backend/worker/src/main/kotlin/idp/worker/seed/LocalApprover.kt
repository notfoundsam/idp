package idp.worker.seed

import idp.sharedkernel.crypto.adapter.KeyManagementSettings
import idp.sharedkernel.domain.isRefusal
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantRequestView
import idp.worker.operatorJournalTenancy
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.io.PrintStream
import java.time.Duration
import java.util.UUID

const val APPROVE_LOCAL = "approve-local"

private const val PENDING = "PENDING"
private const val SUCCESS = 0
private const val REFUSED = 1
private const val NOT_LOCAL = 2

/**
 * The second operator of local scripts, who has no browser to log in to `ops` with: it approves every pending request as
 * `local-seed-approver`, like [LocalSeed] does, oldest first, and then those that came meanwhile. A re-invite it approves is
 * scheduled, and the local `worker` applies it once `idp.ops.change-delay` ran out. It rejects a request it may not approve, so one
 * that never can, such as a re-invite to a tenant offboarded since, stops no later run. The CLI never approves, and no deployed profile
 * has this.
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
            val batch =
                tenancy
                    .requests(PENDING, limit = 1)
                    .requests
                    .filter { seen.add(it.id) }
                    .reversed()
            if (batch.isEmpty()) break
            for (request in batch) {
                if (!approve(request)) refused++
            }
        }
        return if (refused == 0) SUCCESS else REFUSED
    }

    private fun approve(request: TenantRequestView): Boolean =
        try {
            tenancy.approveRequest(request.id, LOCAL_APPROVER, LOCAL_REQUIRED_APPROVALS, counts = EVERY_APPROVAL_COUNTS)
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
}

/** The only source of the one-off runs `approve-local`, `reinvite-local` and `local-product`, outside the scan of `WorkerApplication`: it starts neither the outbox, the jobs nor the seed. */
class LocalApproval {
    @Bean
    @Profile(LOCAL_ONLY)
    fun localTenancy(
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
        @Value("\${idp.ops.change-delay}") changeDelay: Duration,
    ): TenancyService {
        val kms = KeyManagementSettings(newKeys, openBaoAddress, openBaoToken, awsRegion, awsKeyPolicy).service()
        val platform = PlatformTransaction(DriverManagerDataSource(url, username, password))
        return operatorJournalTenancy(platform, kms, platformKekUri, baseDomain, changeDelay)
    }

    @Bean
    @Profile(LOCAL_ONLY)
    fun localProductCommand(
        @Value("\${idp.provisioner.url}") url: String,
        @Value("\${idp.provisioner.username}") username: String,
        @Value("\${idp.provisioner.password}") password: String,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
        @Value("\${idp.egress.allow-local}") localServices: Boolean,
        tenancy: TenancyService,
    ): LocalProductCommand {
        val platform = PlatformTransaction(DriverManagerDataSource(url, username, password))
        return LocalProductCommand(LocalProducts(platform, baseDomain, localServices), tenancy)
    }

    @Bean
    @Profile(LOCAL_ONLY)
    fun localApprover(tenancy: TenancyService) = LocalApprover(tenancy)

    @Bean
    @Profile(LOCAL_ONLY)
    fun localReinvites(tenancy: TenancyService) = LocalReinvites(tenancy)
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
