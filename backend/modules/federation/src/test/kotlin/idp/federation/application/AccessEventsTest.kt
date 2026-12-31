package idp.federation.application

import idp.federation.ADMIN
import idp.federation.Federation
import idp.federation.spMetadata
import idp.federation.subject
import idp.identity.application.GroupService
import idp.identity.application.UserNotFound
import idp.sharedkernel.tenant.TenantContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.util.UUID

class AccessEventsTest :
    FunSpec({
        fun Federation.groups() = GroupService(transaction, audit, clock)

        /** The Service Providers whose access changed by [block], one for each event. */
        fun Federation.changedBy(
            tenant: TenantContext,
            block: FederationService.() -> Unit,
        ): List<UUID> {
            sql.update("DELETE FROM platform.outbox")
            tenant.acting(block)
            return sql
                .queryForList(
                    "SELECT aggregate_id FROM platform.outbox WHERE event_type = ?",
                    UUID::class.java,
                    FederationEvents.SP_ACCESS_CHANGED,
                ).filterNotNull()
        }

        test("a call that lets somebody in or out tells once, and a repeat or a refusal nothing") {
            Federation().run {
                val tenant = tenant()
                val sp = tenant.register()
                val users = listOf(tenant.user("ada@acme.test"), tenant.user("bob@acme.test"))
                val sales = TenantContext.with(tenant) { groups().create("Sales", null, ADMIN) }

                changedBy(tenant) { assign(sp, users, ADMIN) } shouldBe listOf(sp)
                changedBy(tenant) { assign(sp, users, ADMIN) }.shouldBeEmpty()
                changedBy(tenant) { unassign(sp, users, ADMIN) } shouldBe listOf(sp)
                changedBy(tenant) { unassign(sp, users, ADMIN) }.shouldBeEmpty()
                changedBy(tenant) { assignGroups(sp, listOf(sales), ADMIN) } shouldBe listOf(sp)
                changedBy(tenant) { assignGroups(sp, listOf(sales), ADMIN) }.shouldBeEmpty()
                changedBy(tenant) { unassignGroups(sp, listOf(sales), ADMIN) } shouldBe listOf(sp)
                changedBy(tenant) { unassignGroups(sp, listOf(sales), ADMIN) }.shouldBeEmpty()
                changedBy(tenant) {
                    shouldThrow<UserNotFound> { assign(sp, users + UUID.randomUUID(), ADMIN) }
                }.shouldBeEmpty()
            }
        }

        test("a product tells when it stops and when it runs again, and not when its settings change") {
            Federation().run {
                val tenant = tenant()
                val id = UUID.randomUUID()

                fun FederationService.sync(
                    name: String,
                    vararg running: Boolean,
                ) = syncProducts({
                    running.map {
                        ProductSp(
                            id,
                            "https://wiki.test/saml",
                            name,
                            "https://wiki.test/acs",
                            emptyList(),
                            false,
                            SpSettings(),
                            it,
                        )
                    }
                }) { _, _ -> }

                changedBy(tenant) { sync("wiki", true) }.shouldBeEmpty()
                val sp = tenant.acting { runningProduct(id) }!!
                changedBy(tenant) { sync("Wiki", true) }.shouldBeEmpty()
                changedBy(tenant) { sync("Wiki", false) } shouldBe listOf(sp)
                changedBy(tenant) { sync("Wiki", true) } shouldBe listOf(sp)
                changedBy(tenant) { sync("Wiki") } shouldBe listOf(sp)
                changedBy(tenant) { sync("Wiki") }.shouldBeEmpty()
            }
        }

        test("everybody with access is there once, however they got in") {
            Federation().run {
                val tenant = tenant()
                val sp = tenant.register()
                val ada = tenant.user("ada@acme.test")
                val bob = tenant.user("bob@acme.test")
                tenant.user("eve@acme.test")
                TenantContext.with(tenant) {
                    listOf("Sales", "Board").forEach { name ->
                        val group = groups().create(name, null, ADMIN)
                        groups().addMembers(group, listOf(ada, bob), ADMIN)
                        service.assignGroups(sp, listOf(group), ADMIN)
                    }
                    service.assign(sp, listOf(ada), ADMIN)
                }

                tenant.acting { peopleOf(sp) } shouldBe setOf(ada, bob)
                tenant.acting { peopleOf(tenant.register(spMetadata("https://other.test/saml"))) }.shouldBeEmpty()
            }
        }

        test("the subject is the persistent NameID, stays the same, and is another one for another Service Provider") {
            Federation().run {
                val tenant = tenant()
                val sp = tenant.register()
                val ada = tenant.user()
                tenant.acting { assign(sp, listOf(ada), ADMIN) }

                val subject = tenant.acting { subjectOf(sp, ada) }

                tenant.acting { subjectOf(sp, ada) } shouldBe subject
                tenant.acting { signIn(sp, ada) }.subject.nameId shouldBe subject
                tenant.acting { subjectOf(tenant.register(spMetadata("https://other.test/saml")), ada) } shouldNotBe subject
            }
        }
    })
