package idp.app.web

import idp.authentication.application.AuthenticationService
import idp.authentication.application.LoginPressureService
import idp.authentication.application.TrustedDeviceService
import idp.identity.application.AccessLinkService
import idp.identity.application.DeviceCodeService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.PasswordService
import idp.identity.application.TotpService
import idp.identity.application.UserNoticeService
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.TenantTransaction
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration(proxyBeanMethods = false)
class AuthenticationConfiguration {
    @Bean
    fun identityService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
    ) = IdentityService(transaction, keys, audit, OutboxPublisher())

    @Bean
    fun accessLinkService(
        transaction: TenantTransaction,
        identity: IdentityService,
        audit: AuditLog,
    ) = AccessLinkService(transaction, identity, audit)

    @Bean
    fun groupService(
        transaction: TenantTransaction,
        audit: AuditLog,
    ) = GroupService(transaction, audit)

    @Bean
    fun totpService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
    ) = TotpService(transaction, keys, audit, OutboxPublisher())

    @Bean
    fun passkeyService(
        transaction: TenantTransaction,
        audit: AuditLog,
    ) = PasskeyService(transaction, audit, OutboxPublisher())

    @Bean
    fun deviceCodeService(
        transaction: TenantTransaction,
        identity: IdentityService,
        passkeys: PasskeyService,
        audit: AuditLog,
    ) = DeviceCodeService(transaction, identity, passkeys, audit)

    @Bean
    fun passwordService(
        transaction: TenantTransaction,
        identity: IdentityService,
        audit: AuditLog,
    ) = PasswordService(transaction, identity, audit)

    @Bean
    fun userNoticeService(
        transaction: TenantTransaction,
        audit: AuditLog,
        @Value("\${idp.login.notice-hold}") hold: Duration,
    ) = UserNoticeService(transaction, audit, hold)

    @Bean
    fun authenticationService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
        identity: IdentityService,
        totp: TotpService,
        passkeys: PasskeyService,
        devices: TrustedDeviceService,
        @Value("\${idp.login.max-open-flows}") maxOpenFlows: Int,
    ) = AuthenticationService(transaction, keys, audit, identity, totp, passkeys, devices, maxOpenFlows = maxOpenFlows)

    @Bean
    fun trustedDeviceService(
        transaction: TenantTransaction,
        audit: AuditLog,
    ) = TrustedDeviceService(transaction, audit)

    @Bean
    fun loginPressureService(
        transaction: TenantTransaction,
        audit: AuditLog,
    ) = LoginPressureService(transaction, audit, OutboxPublisher())

    @Bean
    fun sessionFilter(authentication: AuthenticationService) =
        FilterRegistrationBean(SessionFilter(authentication)).apply {
            order = SessionFilter.ORDER
            addUrlPatterns("/api/*", "/saml/*")
        }

    @Bean
    fun deviceFilter(devices: TrustedDeviceService) =
        FilterRegistrationBean(DeviceFilter(DeviceLookups(devices::trustedUsers))).apply {
            order = DeviceFilter.ORDER
            addUrlPatterns("/api/*", "/saml/*")
        }
}
