package idp.worker

import idp.catalog.application.ProductAccounts
import idp.catalog.application.ProductOutages
import idp.federation.application.FederationEvents
import idp.federation.application.FederationService
import idp.identity.application.GroupEvents
import idp.identity.application.IdentityEvents
import idp.identity.application.IdentityService
import idp.operators.application.OperatorsService
import idp.operators.application.OpsHost
import idp.outbound.application.Egress
import idp.outbound.application.OutboundEvents
import idp.outbound.application.OutboundService
import idp.outbound.application.OutboundSync
import idp.outbound.application.ProductServices
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.SigningKeys
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyService
import idp.worker.handlers.OutboundCallHandler
import idp.worker.handlers.OutboundRequestHandler
import idp.worker.handlers.ProductOutageMailHandler
import idp.worker.handlers.ProvisioningMailHandler
import idp.worker.mail.MailDispatcher
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles

/** The accounts of users in the services of a tenant, which `worker` alone calls. */
@Configuration(proxyBeanMethods = false)
class OutboundConfiguration {
    @Bean
    fun egress(
        environment: Environment,
        @Value("\${idp.egress.proxy}") proxy: String,
        @Value("\${idp.egress.allow-local}") allowLocal: Boolean,
    ): Egress {
        val deployed = environment.acceptsProfiles(Profiles.of("prod | staging"))
        check(proxy.isNotBlank() || !deployed) {
            "EGRESS_PROXY is missing: a deployed worker calls services of customers only through the proxy, which checks their addresses"
        }
        return Egress(proxy, allowLocal, deployed)
    }

    @Bean
    fun outboundService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
        federation: FederationService,
        egress: Egress,
    ) = OutboundService(transaction, keys, audit, OutboxPublisher(), federation, egress)

    @Bean
    fun productServices(
        platform: PlatformTransaction,
        tenancy: TenancyService,
        keys: SigningKeys,
    ): ProductServices = SignedProductServices(ProductAccounts(platform), tenancy, keys)

    @Bean
    fun outboundSync(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
        identity: IdentityService,
        federation: FederationService,
        outbound: OutboundService,
        products: ProductServices,
        egress: Egress,
    ) = OutboundSync(transaction, keys, audit, identity, federation, outbound, products, egress)

    @Bean
    fun erasedAccountsCleanup(outbound: OutboundService): TenantCleanup = outbound.cleanup

    @Bean
    fun outboundJob(
        tenancy: TenancyService,
        outbound: OutboundService,
        failures: Failures,
    ) = OutboundJob(tenancy, outbound, failures)

    @Bean
    fun productOutageJob(
        tenancy: TenancyService,
        outbound: OutboundService,
        platform: PlatformTransaction,
        failures: Failures,
    ) = ProductOutageJob(tenancy, outbound, ProductOutages(platform, OutboxPublisher()), failures)

    @Bean
    fun productOutageMailHandler(
        operators: OperatorsService,
        mail: MailDispatcher,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
    ) = ProductOutageMailHandler(operators, mail, OpsHost.of(baseDomain))

    @Bean
    fun outboundSyncHandler(
        tenancy: TenancyService,
        sync: OutboundSync,
    ) = OutboundCallHandler(OutboundEvents.SYNC_DUE, tenancy, sync::turn, sync::skip)

    @Bean
    fun outboundCheckHandler(
        tenancy: TenancyService,
        sync: OutboundSync,
    ) = OutboundCallHandler(OutboundEvents.CHECK_DUE, tenancy, sync::check)

    @Bean
    fun provisioningMailHandler(
        outbound: OutboundService,
        federation: FederationService,
        identity: IdentityService,
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = ProvisioningMailHandler(outbound, federation, identity, tenancy, mail)

    @Bean
    fun outboundUserChanged(outbound: OutboundService) = OutboundRequestHandler(IdentityEvents.CHANGED, outbound)

    @Bean
    fun outboundEmailChanged(outbound: OutboundService) = OutboundRequestHandler(IdentityEvents.EMAIL_CHANGED, outbound)

    @Bean
    fun outboundUserErased(outbound: OutboundService) = OutboundRequestHandler(IdentityEvents.ERASED, outbound)

    @Bean
    fun outboundMembersChanged(outbound: OutboundService) = OutboundRequestHandler(GroupEvents.MEMBERS_CHANGED, outbound)

    @Bean
    fun outboundEntitlementsChanged(outbound: OutboundService) = OutboundRequestHandler(TenancyEvents.ENTITLEMENTS_CHANGED, outbound)

    /** A product took another address, runs again or is there at last. */
    @Bean
    fun outboundProductsChanged(outbound: OutboundService) = OutboundRequestHandler(TenancyEvents.PRODUCTS_CHANGED, outbound)

    @Bean
    fun outboundTenantResumed(outbound: OutboundService) = OutboundRequestHandler(TenancyEvents.RESUMED, outbound)

    @Bean
    fun outboundAccessChanged(outbound: OutboundService) =
        OutboundRequestHandler(FederationEvents.SP_ACCESS_CHANGED) { outbound.request(it.aggregateId) }
}
