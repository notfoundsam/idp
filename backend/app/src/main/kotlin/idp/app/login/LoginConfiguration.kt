package idp.app.login

import idp.audience.login.LoginSecurityConfig
import idp.audience.login.LoginThrottleConfig
import idp.audience.login.application.command.BeginDevicePasskeyHandler
import idp.audience.login.application.command.BeginPasskeyEnrollmentHandler
import idp.audience.login.application.command.BeginPasskeyLoginHandler
import idp.audience.login.application.command.BeginTotpEnrollmentHandler
import idp.audience.login.application.command.CompleteFlowHandler
import idp.audience.login.application.command.ConfirmTotpEnrollmentHandler
import idp.audience.login.application.command.FinishDevicePasskeyHandler
import idp.audience.login.application.command.FinishPasskeyEnrollmentHandler
import idp.audience.login.application.command.LoginAttempts
import idp.audience.login.application.command.StartFlowHandler
import idp.audience.login.application.command.SubmitLoginHandler
import idp.audience.login.application.command.SubmitPasskeyHandler
import idp.audience.login.application.command.SubmitPasswordHandler
import idp.audience.login.application.command.SubmitRecoveryCodeHandler
import idp.audience.login.application.command.SubmitTotpHandler
import idp.audience.login.application.command.recovery.AcceptInvitationHandler
import idp.audience.login.application.command.recovery.ConfirmEmailChangeHandler
import idp.audience.login.application.command.recovery.ConfirmPasswordResetHandler
import idp.audience.login.application.command.recovery.RequestEmailChangeHandler
import idp.audience.login.application.command.recovery.RequestPasswordResetHandler
import idp.audience.login.application.query.GetFlowHandler
import idp.audience.login.application.query.GetRefusedLoginHandler
import idp.audience.login.web.DeviceController
import idp.audience.login.web.FlowController
import idp.audience.login.web.RecoveryController
import idp.audience.login.web.RefusedLoginController
import idp.authentication.application.AuthenticationService
import idp.authentication.application.TrustedDeviceService
import idp.federation.application.FederationService
import idp.identity.application.DeviceCodeService
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.PasswordService
import idp.identity.application.TotpService
import idp.identity.application.UserNoticeService
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.tenant.TenantResolver
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.throttle.ThrottleConfig
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class LoginConfiguration {
    @Bean
    fun loginSecurityConfig(): SecurityConfig = LoginSecurityConfig

    @Bean
    fun loginThrottleConfig(): ThrottleConfig = LoginThrottleConfig

    @Bean
    fun loginAttempts(
        authentication: AuthenticationService,
        devices: TrustedDeviceService,
        audit: AuditLog,
        registry: MeterRegistry,
    ) = LoginAttempts(authentication, devices, audit, registry)

    @Bean
    fun startFlowHandler(authentication: AuthenticationService) = StartFlowHandler(authentication)

    @Bean
    fun getFlowHandler(authentication: AuthenticationService) = GetFlowHandler(authentication)

    @Bean
    fun getRefusedLoginHandler(
        identity: IdentityService,
        federation: FederationService,
    ) = GetRefusedLoginHandler(identity, federation)

    @Bean
    fun submitLoginHandler(authentication: AuthenticationService) = SubmitLoginHandler(authentication)

    @Bean
    fun submitPasswordHandler(
        authentication: AuthenticationService,
        passwords: PasswordService,
        attempts: LoginAttempts,
    ) = SubmitPasswordHandler(authentication, passwords, attempts)

    @Bean
    fun submitTotpHandler(
        authentication: AuthenticationService,
        totp: TotpService,
        attempts: LoginAttempts,
    ) = SubmitTotpHandler(authentication, totp, attempts)

    @Bean
    fun submitRecoveryCodeHandler(
        authentication: AuthenticationService,
        totp: TotpService,
        attempts: LoginAttempts,
    ) = SubmitRecoveryCodeHandler(authentication, totp, attempts)

    @Bean
    fun beginPasskeyLoginHandler(
        authentication: AuthenticationService,
        passkeys: PasskeyService,
    ) = BeginPasskeyLoginHandler(authentication, passkeys)

    @Bean
    fun submitPasskeyHandler(
        authentication: AuthenticationService,
        passkeys: PasskeyService,
        attempts: LoginAttempts,
    ) = SubmitPasskeyHandler(authentication, passkeys, attempts)

    @Bean
    fun beginTotpEnrollmentHandler(
        authentication: AuthenticationService,
        totp: TotpService,
    ) = BeginTotpEnrollmentHandler(authentication, totp)

    @Bean
    fun confirmTotpEnrollmentHandler(
        authentication: AuthenticationService,
        totp: TotpService,
        attempts: LoginAttempts,
    ) = ConfirmTotpEnrollmentHandler(authentication, totp, attempts)

    @Bean
    fun beginPasskeyEnrollmentHandler(
        authentication: AuthenticationService,
        passkeys: PasskeyService,
    ) = BeginPasskeyEnrollmentHandler(authentication, passkeys)

    @Bean
    fun finishPasskeyEnrollmentHandler(
        authentication: AuthenticationService,
        passkeys: PasskeyService,
        totp: TotpService,
        attempts: LoginAttempts,
    ) = FinishPasskeyEnrollmentHandler(authentication, passkeys, totp, attempts)

    @Bean
    fun beginDevicePasskeyHandler(
        codes: DeviceCodeService,
        identity: IdentityService,
        passkeys: PasskeyService,
        audit: AuditLog,
    ) = BeginDevicePasskeyHandler(codes, identity, passkeys, audit)

    @Bean
    fun finishDevicePasskeyHandler(
        codes: DeviceCodeService,
        totp: TotpService,
        audit: AuditLog,
    ) = FinishDevicePasskeyHandler(codes, totp, audit)

    @Bean
    fun completeFlowHandler(
        authentication: AuthenticationService,
        notices: UserNoticeService,
        audit: AuditLog,
    ) = CompleteFlowHandler(authentication, notices, audit)

    @Bean
    fun acceptInvitationHandler(
        transaction: TenantTransaction,
        authentication: AuthenticationService,
        identity: IdentityService,
        passwords: PasswordService,
        tenants: TenantResolver,
        audit: AuditLog,
    ) = AcceptInvitationHandler(transaction, authentication, identity, passwords, tenants, audit)

    @Bean
    fun requestPasswordResetHandler(identity: IdentityService) = RequestPasswordResetHandler(identity)

    @Bean
    fun confirmPasswordResetHandler(
        transaction: TenantTransaction,
        authentication: AuthenticationService,
        identity: IdentityService,
        passwords: PasswordService,
        tenants: TenantResolver,
        audit: AuditLog,
    ) = ConfirmPasswordResetHandler(transaction, authentication, identity, passwords, tenants, audit)

    @Bean
    fun requestEmailChangeHandler(identity: IdentityService) = RequestEmailChangeHandler(identity)

    @Bean
    fun confirmEmailChangeHandler(
        identity: IdentityService,
        audit: AuditLog,
    ) = ConfirmEmailChangeHandler(identity, audit)

    @Bean
    fun flowController(
        commands: CommandBus,
        queries: QueryBus,
    ) = FlowController(commands, queries)

    @Bean
    fun recoveryController(commands: CommandBus) = RecoveryController(commands)

    @Bean
    fun deviceController(commands: CommandBus) = DeviceController(commands)

    @Bean
    fun refusedLoginController(queries: QueryBus) = RefusedLoginController(queries)
}
