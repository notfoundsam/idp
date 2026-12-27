package idp.app.web

import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.web.BusExceptionAdvice
import idp.sharedkernel.web.ClientIpFilter
import idp.sharedkernel.web.ClientIpResolver
import idp.sharedkernel.web.RequestSizeFilter
import idp.sharedkernel.web.SecurityHeadersFilter
import idp.sharedkernel.web.ServerKey
import idp.sharedkernel.web.TlsGuard
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.util.unit.DataSize

private const val API = "/api/*"
private const val METADATA_UPLOAD = "/api/admin/service-providers"
private const val USERS_UPLOAD = "/api/admin/user-imports"

const val REQUEST_SIZE_ORDER = ClientVersionFilter.ORDER + 1

@Configuration(proxyBeanMethods = false)
class WebConfiguration {
    @Bean
    fun tlsGuard(environment: Environment) = TlsGuard(environment, serves = true)

    @Bean
    fun serverKey() = ServerKey()

    @Bean
    fun securityHeadersFilter() = SecurityHeadersFilter()

    @Bean
    fun clientIpFilter(
        @Value("\${idp.client-ip.trusted-header}") trustedHeader: String,
    ) = ClientIpFilter(ClientIpResolver(trustedHeader.ifBlank { null }))

    @Bean
    fun clientVersionFilter(
        @Value("\${idp.release.version}") appVersion: String,
        @Value("\${idp.release.min-client-version}") minClientVersion: String,
    ) = FilterRegistrationBean(ClientVersionFilter(appVersion, minClientVersion)).apply {
        order = ClientVersionFilter.ORDER
        addUrlPatterns(API)
    }

    @Bean
    fun requestSizeFilter(
        @Value("\${idp.login.max-request-size}") maxSize: DataSize,
        @Value("\${idp.admin.max-metadata-upload}") maxMetadata: DataSize,
        @Value("\${idp.admin.max-upload-size}") maxUsers: DataSize,
    ): FilterRegistrationBean<RequestSizeFilter> {
        val uploads = mapOf(METADATA_UPLOAD to maxMetadata.toBytes(), USERS_UPLOAD to maxUsers.toBytes())
        return FilterRegistrationBean(RequestSizeFilter(maxSize.toBytes(), uploads, setOf(SCIM_API))).apply {
            order = REQUEST_SIZE_ORDER
            addUrlPatterns(API, "/saml/*")
        }
    }

    @Bean
    fun csrfFilter(audit: AuditLog) =
        FilterRegistrationBean(CsrfFilter(audit)).apply {
            order = CsrfFilter.ORDER
            addUrlPatterns(API)
        }

    @Bean
    fun busExceptionAdvice() = BusExceptionAdvice()
}
