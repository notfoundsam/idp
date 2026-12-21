package idp.tenancy.adapters.persistence

import idp.db.jooq.platform.tables.AdminReinvites.ADMIN_REINVITES
import idp.tenancy.domain.AdminReinvite
import org.jooq.DSLContext

internal class AdminReinvites {
    fun add(
        dsl: DSLContext,
        reinvite: AdminReinvite,
    ) {
        dsl
            .insertInto(ADMIN_REINVITES)
            .set(ADMIN_REINVITES.ID, reinvite.id)
            .set(ADMIN_REINVITES.TENANT_ID, reinvite.tenantId)
            .set(ADMIN_REINVITES.CONTACT_CIPHERTEXT, reinvite.contactCiphertext)
            .execute()
    }
}
