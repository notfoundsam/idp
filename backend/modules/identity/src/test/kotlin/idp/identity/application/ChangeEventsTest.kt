package idp.identity.application

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.maps.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID

private const val ADA = "ada@acme.test"
private val ADMIN = Actor.User(UUID.randomUUID())
private val CHANGES = listOf(IdentityEvents.CHANGED, IdentityEvents.EMAIL_CHANGED, IdentityEvents.ERASED, GroupEvents.MEMBERS_CHANGED)

private object NoRecords : AuditLog {
    override fun recordChange(record: AuditRecord) = Unit

    override fun recordDenial(record: AuditRecord) = Unit
}

/** What whoever keeps a copy of the users elsewhere hears of. */
private class Changing {
    private val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("app_runtime")
    private val transaction = TenantTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    private val outbox = OutboxPublisher()
    val identity = IdentityService(transaction, keys, NoRecords, outbox)
    val directory = DirectoryService(transaction, keys, NoRecords, outbox, identity)
    val groups = GroupService(transaction, NoRecords)
    val imports = UserImportService(transaction, keys, NoRecords, outbox, identity, groups)
    private val tenantId = database.tenantSchema()
    private val context = TenantContext(tenantId, kms.createKey("tenant-${UUID.randomUUID()}"))

    init {
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", tenantId)
        acting { keys.createTenantKey() }
    }

    fun <T> acting(block: () -> T): T = TenantContext.with(context, block)

    fun active(email: String = ADA): UUID =
        acting {
            identity.invite(email, UserRole.USER, ADMIN).also {
                identity.acceptInvitation(checkNotNull(identity.issueInvitation(it, ADMIN)), Actor.Anonymous)
            }
        }

    /** The events of [CHANGES] that [block] published, each with whom it is about. */
    fun publishedBy(block: () -> Unit): List<Pair<String, UUID>> {
        sql.update("DELETE FROM platform.outbox")
        acting(block)
        return sql
            .query("SELECT event_type, aggregate_id FROM platform.outbox") { row, _ ->
                row.getString(1) to row.getObject(2, UUID::class.java)
            }.filter { it.first in CHANGES }
    }
}

class ChangeEventsTest :
    FunSpec({
        test("an admin or the user changes them") {
            Changing().run {
                val ada = active()
                val changed = listOf(IdentityEvents.CHANGED to ada)

                publishedBy { identity.updateProfile(ada, ProfileChange("Ada", null), ADMIN) } shouldBe changed
                publishedBy { identity.changeUsername(ada, "ada", ADMIN) } shouldBe changed
                publishedBy { identity.changeUsername(ada, "ada", ADMIN) }.shouldBeEmpty()
                publishedBy { identity.block(ada, ADMIN) } shouldBe changed
                publishedBy { identity.unblock(ada, ADMIN) } shouldBe changed
                publishedBy { identity.eraseUser(ada, ADMIN) } shouldBe listOf(IdentityEvents.ERASED to ada)
            }
        }

        test("a refused change is heard of by nobody") {
            Changing().run {
                val ada = active()
                publishedBy { shouldThrow<Exception> { identity.unblock(ada, ADMIN) } }.shouldBeEmpty()
            }
        }

        test("a directory changes them once for one call, and a call that says nothing new is silent") {
            Changing().run {
                fun change(
                    id: UUID,
                    email: String? = null,
                    name: String? = null,
                    active: Boolean? = null,
                ) = publishedBy { directory.change(id, DirectoryChange(login = email, name = name, active = active), ADMIN) }
                val ada = active()
                val bob = acting { identity.invite("bob@acme.test", UserRole.USER, ADMIN) }

                change(ada, name = "Ada", active = true) shouldBe listOf(IdentityEvents.CHANGED to ada)
                change(ada, name = "Ada", active = true).shouldBeEmpty()
                change(ada, name = "Countess", active = false) shouldBe listOf(IdentityEvents.CHANGED to ada)
                change(ada, active = true) shouldBe listOf(IdentityEvents.CHANGED to ada)
                change(bob, email = "robert@acme.test") shouldBe listOf(IdentityEvents.CHANGED to bob)
                change(ada, email = "ada2@acme.test") shouldContainExactlyInAnyOrder
                    listOf(IdentityEvents.CHANGED to ada, IdentityEvents.EMAIL_CHANGED to ada)
                publishedBy { directory.release(ada, ADMIN) } shouldBe listOf(IdentityEvents.CHANGED to ada)
            }
        }

        test("a group tells once for each call that moved somebody") {
            Changing().run {
                val ada = active()
                val bob = active("bob@acme.test")
                val sales = acting { groups.create("Sales", null, ADMIN) }
                val moved = listOf(GroupEvents.MEMBERS_CHANGED to sales)

                publishedBy { groups.addMembers(sales, listOf(ada, bob), ADMIN) } shouldBe moved
                publishedBy { groups.addMembers(sales, listOf(ada, bob), ADMIN) }.shouldBeEmpty()
                publishedBy { groups.change(sales, "Selling", null, 0, ADMIN) }.shouldBeEmpty()
                publishedBy { groups.removeMembers(sales, listOf(ada), ADMIN) } shouldBe moved
                publishedBy { groups.removeMembers(sales, listOf(ada), ADMIN) }.shouldBeEmpty()
                publishedBy { groups.delete(sales, ADMIN) } shouldBe moved
                val empty = acting { groups.create("Empty", null, ADMIN) }
                publishedBy { groups.delete(empty, ADMIN) }.shouldBeEmpty()
            }
        }

        test("a group of a directory tells the same") {
            Changing().run {
                val ada = active()
                val sales = acting { groups.createManaged("Sales", null, emptySet(), ADMIN).id }
                val moved = listOf(GroupEvents.MEMBERS_CHANGED to sales)

                publishedBy { groups.changeManaged(sales, null, null, listOf(MemberEdit.Replace(setOf(ada))), ADMIN) } shouldBe moved
                publishedBy { groups.changeManaged(sales, "Selling", null, listOf(MemberEdit.Add(setOf(ada))), ADMIN) }.shouldBeEmpty()
                publishedBy { groups.deleteManaged(sales, ADMIN) } shouldBe moved
            }
        }

        test("a batch of an import tells once for each group, and for each user it renamed") {
            Changing().run {
                val ada = active()
                val import = acting { imports.upload("email,name,groups\n$ADA,Ada,Sales\nbob@acme.test,Bob,Sales\n".toByteArray(), ADMIN) }
                acting {
                    imports.check(import, 0)
                    imports.start(import, ADMIN)
                }

                val published = publishedBy { imports.applyNext(import, 2) }

                val sales = acting { groups.groups() }.single().id
                published shouldContainExactlyInAnyOrder listOf(IdentityEvents.CHANGED to ada, GroupEvents.MEMBERS_CHANGED to sales)
            }
        }

        test("the revision of a user grows with the user and the profile, and somebody who is gone has none") {
            Changing().run {
                val ada = active()

                fun standing() = acting { identity.standings(listOf(ada, UUID.randomUUID())) }.shouldHaveSize(1).let { it.getValue(ada) }
                val first = standing()

                acting { identity.updateProfile(ada, ProfileChange("Ada", null), ADMIN) }
                val named = standing()
                acting { identity.block(ada, ADMIN) }
                val blocked = standing()

                listOf(first.blocked, named.blocked, blocked.blocked) shouldContainExactly listOf(false, false, true)
                named.revision shouldBeGreaterThan first.revision
                blocked.revision shouldBeGreaterThan named.revision
            }
        }

        test("10,000 IDs are asked for at once") {
            Changing().run {
                val ada = active()
                acting { identity.standings(List(10_000) { UUID.randomUUID() } + ada) }.keys shouldBe setOf(ada)
                acting { identity.standings(emptyList()) } shouldBe emptyMap()
            }
        }
    })
