package idp.app.scim

import idp.app.web.BearerRefusals
import idp.app.web.SCIM_API
import idp.audience.scim.ScimSecurityConfig
import idp.audience.scim.ScimThrottleConfig
import idp.audience.scim.application.command.ChangeScimGroupHandler
import idp.audience.scim.application.command.ChangeScimUserHandler
import idp.audience.scim.application.command.CreateScimGroupHandler
import idp.audience.scim.application.command.CreateScimUserHandler
import idp.audience.scim.application.command.DeleteScimGroupHandler
import idp.audience.scim.application.command.DeleteScimUserHandler
import idp.audience.scim.application.query.FindScimGroupsHandler
import idp.audience.scim.application.query.FindScimUsersHandler
import idp.audience.scim.application.query.GetScimGroupHandler
import idp.audience.scim.application.query.GetScimUserHandler
import idp.audience.scim.web.ScimAdvice
import idp.audience.scim.web.ScimController
import idp.authentication.application.AuthenticationService
import idp.identity.application.DirectoryService
import idp.identity.application.DirectoryTokenService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.ThrottleConfig
import idp.sharedkernel.throttle.ThrottleKeys
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.util.unit.DataSize

@Configuration(proxyBeanMethods = false)
class ScimConfiguration {
    @Bean
    fun scimSecurityConfig(): SecurityConfig = ScimSecurityConfig

    @Bean
    fun scimThrottleConfig(): ThrottleConfig = ScimThrottleConfig

    @Bean
    fun directoryService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
        identity: IdentityService,
    ) = DirectoryService(transaction, keys, audit, OutboxPublisher(), identity)

    @Bean
    fun directoryTokenService(
        transaction: TenantTransaction,
        audit: AuditLog,
    ) = DirectoryTokenService(transaction, audit, OutboxPublisher())

    @Bean
    fun scimAuthenticationFilter(
        tokens: DirectoryTokenService,
        limiter: ObjectProvider<RateLimiter>,
        keys: ObjectProvider<ThrottleKeys>,
        @Value("\${idp.scim.max-request-size}") maxBody: DataSize,
    ) = FilterRegistrationBean(ScimAuthenticationFilter(tokens, BearerRefusals("directory", limiter, keys), maxBody)).apply {
        order = ScimAuthenticationFilter.ORDER
        addUrlPatterns("$SCIM_API*")
    }

    @Bean
    fun createScimUserHandler(directory: DirectoryService) = CreateScimUserHandler(directory)

    @Bean
    fun changeScimUserHandler(
        directory: DirectoryService,
        authentication: AuthenticationService,
    ) = ChangeScimUserHandler(directory, authentication)

    @Bean
    fun deleteScimUserHandler(
        directory: DirectoryService,
        authentication: AuthenticationService,
    ) = DeleteScimUserHandler(directory, authentication)

    @Bean
    fun createScimGroupHandler(groups: GroupService) = CreateScimGroupHandler(groups)

    @Bean
    fun changeScimGroupHandler(groups: GroupService) = ChangeScimGroupHandler(groups)

    @Bean
    fun deleteScimGroupHandler(groups: GroupService) = DeleteScimGroupHandler(groups)

    @Bean
    fun getScimUserHandler(directory: DirectoryService) = GetScimUserHandler(directory)

    @Bean
    fun findScimUsersHandler(directory: DirectoryService) = FindScimUsersHandler(directory)

    @Bean
    fun getScimGroupHandler(groups: GroupService) = GetScimGroupHandler(groups)

    @Bean
    fun findScimGroupsHandler(groups: GroupService) = FindScimGroupsHandler(groups)

    @Bean
    fun scimController(
        commands: CommandBus,
        queries: QueryBus,
    ) = ScimController(commands, queries)

    @Bean
    fun scimAdvice() = ScimAdvice()
}
