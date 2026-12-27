package idp.ops.web

import idp.sharedkernel.web.ClientIpFilter
import idp.sharedkernel.web.ClientIpResolver
import idp.sharedkernel.web.SecurityHeadersFilter
import idp.sharedkernel.web.ServerKey
import idp.sharedkernel.web.TlsGuard
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles

const val LOCAL = "local"
const val LOCAL_OPERATOR = "local-operator"
private val DEPLOYED = listOf("prod", "staging")

@Configuration(proxyBeanMethods = false)
class WebConfiguration {
    @Bean
    fun tlsGuard(environment: Environment) = TlsGuard(environment, serves = true)

    @Bean
    fun serverKey() = ServerKey()

    @Bean
    fun securityHeadersFilter() = SecurityHeadersFilter(PAGE_POLICY)

    @Bean
    fun clientIpFilter(
        @Value("\${idp.client-ip.trusted-header}") trustedHeader: String,
    ) = ClientIpFilter(ClientIpResolver(trustedHeader.ifBlank { null }))
}

/** The CLI names its caller `local-operator` in this profile instead of asking IAM. */
@Configuration(proxyBeanMethods = false)
@Profile(LOCAL)
class LocalProfileGuard(
    environment: Environment,
) {
    init {
        DEPLOYED.forEach { profile ->
            check(!environment.acceptsProfiles(Profiles.of(profile))) { "The $LOCAL profile is refused beside the $profile one" }
        }
    }
}
