package idp.federation.application

import idp.federation.ADMIN
import idp.federation.Federation
import idp.federation.IP
import idp.federation.spMetadata
import idp.federation.subject
import idp.identity.application.GroupNotFound
import idp.identity.application.GroupService
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.tenant.TenantContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.UUID

class GroupAccessTest :
    FunSpec({
        fun <T> Federation.grouping(
            tenant: TenantContext,
            block: GroupService.() -> T,
        ): T = TenantContext.with(tenant) { GroupService(transaction, audit, clock).block() }

        fun Federation.group(
            tenant: TenantContext,
            name: String,
            vararg members: UUID,
        ): UUID = grouping(tenant) { create(name, null, ADMIN).also { addMembers(it, members.toList(), ADMIN) } }

        test("a member gets in, who joins later too, and whoever leaves is out") {
            Federation().run {
                val tenant = tenant()
                val sp = tenant.register()
                val ada = tenant.user("ada@acme.test")
                val bob = tenant.user("bob@acme.test")
                val sales = group(tenant, "Sales", ada)
                tenant.acting { signIn(sp, ada) } shouldBe SignIn.Denied(needsEmail = false)

                tenant.acting { assignGroups(sp, listOf(sales), ADMIN, IP) }

                tenant.acting { signIn(sp, ada) }.shouldBeInstanceOf<SignIn.Granted>()
                tenant.acting { signIn(sp, bob) } shouldBe SignIn.Denied(needsEmail = false)
                grouping(tenant) { addMembers(sales, listOf(bob), ADMIN) }
                tenant.acting { signIn(sp, bob) }.shouldBeInstanceOf<SignIn.Granted>()
                grouping(tenant) { removeMembers(sales, listOf(ada), ADMIN) }
                tenant.acting { signIn(sp, ada) } shouldBe SignIn.Denied(needsEmail = false)
                tenant.acting { isAssigned(sp, ada) } shouldBe false
            }
        }

        test("of two ways in, either is enough, and the card tells both") {
            Federation().run {
                val tenant = tenant()
                val sp = tenant.register()
                val ada = tenant.user()
                val sales = group(tenant, "Sales", ada)
                val board = group(tenant, "Board", ada)
                tenant.acting { assign(sp, listOf(ada), ADMIN) }
                tenant.acting { assignGroups(sp, listOf(sales, board), ADMIN) }

                tenant.acting { accessOf(ada) }.single().run { listOf(serviceProvider.id, direct, groups) } shouldBe
                    listOf(sp, true, listOf("Board", "Sales"))
                tenant.acting { unassign(sp, listOf(ada), ADMIN) }
                tenant.acting { unassignGroups(sp, listOf(sales), ADMIN) }
                tenant.acting { accessOf(ada) }.single().run { listOf(direct, groups) } shouldBe listOf(false, listOf("Board"))
                tenant.acting { signIn(sp, ada) }.shouldBeInstanceOf<SignIn.Granted>()

                grouping(tenant) { delete(board, ADMIN) }

                tenant.acting { signIn(sp, ada) } shouldBe SignIn.Denied(needsEmail = false)
                tenant.acting { accessOf(ada) }.shouldBeEmpty()
                tenant.acting { assignedGroups(sp) }.shouldBeEmpty()
            }
        }

        test("a repeat changes nothing and only what changed is recorded") {
            Federation().run {
                val tenant = tenant()
                val sp = tenant.register()
                val sales = group(tenant, "Sales")

                repeat(2) { tenant.acting { assignGroups(sp, listOf(sales, sales), ADMIN, IP) } }
                repeat(2) { tenant.acting { unassignGroups(sp, listOf(sales), ADMIN, IP) } }

                val details = mapOf("sp_id" to "$sp")
                audit.of("sp.group_assigned") shouldBe
                    listOf(AuditRecord(ADMIN, "sp.group_assigned", AuditTarget.group(sales), IP, details))
                audit.of("sp.group_unassigned") shouldHaveSize 1
            }
        }

        test("an unknown group leaves every group of the list out, and an unknown Service Provider takes none") {
            Federation().run {
                val tenant = tenant()
                val sp = tenant.register()
                val sales = group(tenant, "Sales")

                shouldThrow<GroupNotFound> { tenant.acting { assignGroups(sp, listOf(sales, UUID.randomUUID()), ADMIN) } }
                shouldThrow<ServiceProviderNotFound> { tenant.acting { assignGroups(UUID.randomUUID(), listOf(sales), ADMIN) } }

                tenant.acting { assignedGroups(sp) }.shouldBeEmpty()
            }
        }

        test("a group names what it opens, and a removed Service Provider leaves it") {
            Federation().run {
                val tenant = tenant()
                val wiki = tenant.register(name = "Wiki")
                val board = tenant.register(spMetadata("https://board.example/saml"), "Board")
                val sales = group(tenant, "Sales")
                tenant.acting {
                    assignGroups(wiki, listOf(sales), ADMIN)
                    assignGroups(board, listOf(sales), ADMIN)
                }

                tenant.acting { servicesOfGroup(sales) }.map { it.name } shouldBe listOf("Board", "Wiki")
                tenant.acting { removeServiceProvider(wiki, ADMIN) }
                tenant.acting { servicesOfGroup(sales) }.map { it.id } shouldBe listOf(board)
            }
        }

        test("a product that lets go of a user leaves the way through a group, and a stopped one lets nobody in") {
            Federation().run {
                val tenant = tenant()
                val productId = UUID.randomUUID()

                fun product(running: Boolean) =
                    ProductSp(
                        productId,
                        "https://wiki.test/saml",
                        "Wiki",
                        "https://wiki.test/acs",
                        emptyList(),
                        false,
                        SpSettings(),
                        running,
                    )
                tenant.acting { syncProducts({ listOf(product(running = true)) }) { _, _ -> } }
                val sp = tenant.acting { runningProduct(productId) }.shouldNotBeNull()
                val ada = tenant.user()
                val sales = group(tenant, "Sales", ada)
                tenant.acting { assignGroups(sp, listOf(sales), ADMIN) }
                val subject = tenant.acting { admit(sp, ada, ADMIN) }

                tenant.acting { dismiss(sp, subject, ADMIN) }

                tenant.acting { signIn(sp, ada) }.subject.nameId shouldBe subject
                tenant.acting { syncProducts({ listOf(product(running = false)) }) { _, _ -> } }
                tenant.acting { signIn(sp, ada) } shouldBe SignIn.Denied(needsEmail = false)
            }
        }
    })
