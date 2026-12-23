package idp.ops.web

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.Resource
import org.springframework.http.CacheControl
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.resource.PathResourceResolver
import java.time.Duration

/** The policy of `infra/web/security-headers.json`, which the pages of the other apps get from nginx and CloudFront. */
const val PAGE_POLICY =
    "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; font-src 'self'; connect-src 'self'; " +
        "manifest-src 'self'; form-action 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'"

private const val INDEX = "index.html"
private const val ASSETS = "assets/"
private val ASSET_LIFETIME: Duration = Duration.ofDays(365)

/**
 * Serves the operator UI of `frontend/apps/ops` outside `/api/`, with the caching of `infra/web/spa-routes.json`: a hashed asset is
 * kept for a year, and the page is checked on every load so a release reaches an open browser. A path of the app without a file
 * gets the page, which routes in the browser; an API path or a missing asset never does, so an old tab learns that it must reload.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
class OperatorPages(
    @Value("\${spring.web.resources.static-locations}") private val locations: Array<String>,
) : WebMvcConfigurer {
    private val folders = locations.map { if (it.endsWith("/")) it else "$it/" }

    override fun addViewControllers(registry: ViewControllerRegistry) {
        registry.addViewController("/").setViewName("forward:/$INDEX")
    }

    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        registry
            .addResourceHandler("/$ASSETS**")
            .addResourceLocations(*folders.map { "$it$ASSETS" }.toTypedArray())
            .setCacheControl(CacheControl.maxAge(ASSET_LIFETIME).cachePublic().immutable())
        registry
            .addResourceHandler("/**")
            .addResourceLocations(*folders.toTypedArray())
            .setCacheControl(CacheControl.noCache())
            .resourceChain(false)
            .addResolver(PageFallback())
    }

    private class PageFallback : PathResourceResolver() {
        override fun getResource(
            resourcePath: String,
            location: Resource,
        ): Resource? = super.getResource(resourcePath, location) ?: if (page(resourcePath)) super.getResource(INDEX, location) else null

        private fun page(path: String): Boolean =
            !path.startsWith("api/") && path != "api" && !path.startsWith(ASSETS) && '.' !in path.substringAfterLast('/')
    }
}
