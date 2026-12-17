package idp.audience.admin.web

import idp.audience.admin.application.query.EntitlementsResponse
import idp.audience.admin.application.query.GetEntitlements
import idp.sharedkernel.bus.QueryBus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/admin/entitlements")
class AdminEntitlementsController(
    private val queries: QueryBus,
) {
    @GetMapping
    fun entitlements(): EntitlementsResponse = queries.ask(GetEntitlements())
}
