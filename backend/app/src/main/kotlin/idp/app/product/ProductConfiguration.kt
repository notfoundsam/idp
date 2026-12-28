package idp.app.product

import idp.app.web.BearerRefusals
import idp.app.web.PRODUCT_API
import idp.audience.product.ProductSecurityConfig
import idp.audience.product.ProductThrottleConfig
import idp.audience.product.application.ProductAccess
import idp.audience.product.application.command.EnsureProductUserHandler
import idp.audience.product.application.command.RemoveProductUserHandler
import idp.audience.product.application.query.GetSigningKeysHandler
import idp.audience.product.web.ProductAdvice
import idp.audience.product.web.ProductUsersController
import idp.audience.product.web.SigningKeysController
import idp.catalog.application.ProductAuthentication
import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.SigningKeys
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.ThrottleConfig
import idp.sharedkernel.throttle.ThrottleKeys
import idp.tenancy.application.HeldProductsService
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration(proxyBeanMethods = false)
class ProductConfiguration {
    @Bean
    fun productSecurityConfig(): SecurityConfig = ProductSecurityConfig

    @Bean
    fun productThrottleConfig(): ThrottleConfig = ProductThrottleConfig

    @Bean
    fun productAuthentication(
        platform: PlatformTransaction,
        @Value("\${idp.products.cache-ttl}") ttl: Duration,
    ) = ProductAuthentication(platform, ttl)

    @Bean
    fun productAuthenticationFilter(
        products: ProductAuthentication,
        limiter: ObjectProvider<RateLimiter>,
        keys: ObjectProvider<ThrottleKeys>,
    ) = FilterRegistrationBean(ProductAuthenticationFilter(products, BearerRefusals("product", limiter, keys))).apply {
        order = ProductAuthenticationFilter.ORDER
        addUrlPatterns("$PRODUCT_API*")
    }

    @Bean
    fun productAccess(
        federation: FederationService,
        platform: PlatformTransaction,
    ) = ProductAccess(federation, HeldProductsService(platform))

    @Bean
    fun ensureProductUserHandler(
        access: ProductAccess,
        identity: IdentityService,
        federation: FederationService,
    ) = EnsureProductUserHandler(access, identity, federation)

    @Bean
    fun removeProductUserHandler(
        access: ProductAccess,
        federation: FederationService,
    ) = RemoveProductUserHandler(access, federation)

    @Bean
    fun getSigningKeysHandler(keys: SigningKeys) = GetSigningKeysHandler(keys)

    @Bean
    fun signingKeysController(queries: QueryBus) = SigningKeysController(queries)

    @Bean
    fun productUsersController(commands: CommandBus) = ProductUsersController(commands)

    @Bean
    fun productAdvice() = ProductAdvice()
}
