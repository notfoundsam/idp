package idp.audience.scim.application

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.web.ClientIp

internal fun clientIp(): String? = ClientIp.currentOrNull()?.address

/** Every message here has a permission that only a directory holds, so Security let it through only with a checked token. */
internal fun currentDirectory(): Actor.Directory = checkNotNull(SecurityContext.currentOrNull()).actor as Actor.Directory

/** A page of [items] out of [total]. */
class Listed<T>(
    val items: List<T>,
    val total: Int,
)
