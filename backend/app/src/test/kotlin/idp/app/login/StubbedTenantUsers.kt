package idp.app.login

import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.TenantSize
import idp.sharedkernel.throttle.TenantUsers
import org.springframework.context.annotation.Primary
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Sizes each tenant as a test says, so it can be large without writing its users. Passed to `LoginEnvironment.start` as a source:
 * without a stereotype the scan of `idp.app` leaves it out of the other tests.
 */
@Primary
class StubbedTenantUsers : TenantUsers {
    override fun size(): TenantSize =
        TenantSize(checkNotNull(counts[TenantContext.current().tenantId]) { "The test gave this tenant no size" })

    companion object {
        val counts = ConcurrentHashMap<UUID, Long>()
    }
}
