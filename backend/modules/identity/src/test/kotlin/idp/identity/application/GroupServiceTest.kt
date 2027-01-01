package idp.identity.application

import idp.identity.domain.InvalidGroup
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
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
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

private const val IP = "198.51.100.7"
private val ADMIN = Actor.User(UUID.randomUUID())

private class GroupRecords : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = error("groups deny nothing themselves")
}

private class Grouping {
    private val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("app_runtime")
    private val transaction = TenantTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    val audit = GroupRecords()
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher())
    val groups = GroupService(transaction, audit)

    fun tenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun <T> TenantContext.acting(block: GroupService.() -> T): T = TenantContext.with(this) { groups.block() }

    fun TenantContext.user(name: String): UUID =
        TenantContext.with(this) { identity.invite("$name@acme.test", UserRole.USER, ADMIN) }.also { audit.changes.clear() }

    fun TenantContext.table(name: String) = "\"${TenantSchema(tenantId).name}\".$name"
}

class GroupServiceTest :
    FunSpec({
        test("a group is created with its text trimmed, listed by name with its members, and audited") {
            Grouping().run {
                val tenant = tenant()
                val ada = tenant.user("ada")

                val sales = tenant.acting { create("  Sales ", " ", ADMIN, IP) }
                val board = tenant.acting { create("board", "Meets on Mondays", ADMIN, IP) }
                tenant.acting { addMembers(sales, listOf(ada), ADMIN, IP) }

                tenant.acting { groups() }.map { listOf(it.id, it.name, it.description, it.members) } shouldBe
                    listOf(listOf(board, "board", "Meets on Mondays", 0), listOf(sales, "Sales", null, 1))
                audit.changes.first() shouldBe
                    AuditRecord(ADMIN, "group.created", AuditTarget.group(sales), IP, mapOf("name" to "Sales"))
                audit.changes.last() shouldBe
                    AuditRecord(ADMIN, "group.member_added", AuditTarget.user(ada), IP, mapOf("group_id" to "$sales"))
            }
        }

        test("a name is taken whatever its case, for a new group and a renamed one, and free again once the group is gone") {
            Grouping().run {
                val tenant = tenant()
                val sales = tenant.acting { create("Sales", null, ADMIN) }
                val board = tenant.acting { create("Board", null, ADMIN) }

                shouldThrow<GroupNameTaken> { tenant.acting { create("SALES", null, ADMIN) } }
                shouldThrow<GroupNameTaken> { tenant.acting { change(board, "sales", null, 0, ADMIN) } }
                tenant.acting { change(sales, "SALES", null, 0, ADMIN) } shouldBe 1
                tenant.acting { delete(sales, ADMIN) }
                tenant.acting { change(board, "Sales", null, 0, ADMIN) } shouldBe 1
            }
        }

        test("two callers who create one name at the same time end in one group") {
            Grouping().run {
                val tenant = tenant()
                val callers = Executors.newFixedThreadPool(6)

                val outcomes =
                    try {
                        callers
                            .invokeAll(List(6) { Callable { runCatching { tenant.acting { create("Sales", null, ADMIN) } } } })
                            .map { it.get() }
                    } finally {
                        callers.shutdownNow()
                    }

                outcomes.count { it.isSuccess } shouldBe 1
                outcomes.mapNotNull { it.exceptionOrNull() }.forEach { (it is GroupNameTaken) shouldBe true }
                tenant.acting { groups() } shouldHaveSize 1
            }
        }

        test("a directory puts anybody of the tenant into its group, and nobody else") {
            Grouping().run {
                val tenant = tenant()
                val members =
                    setOf(
                        tenant.user("ada"),
                        TenantContext.with(tenant) { identity.invite(null, UserRole.USER, ADMIN, username = "00123") },
                    )
                val floor = tenant.acting { createManaged("Floor", null, members, ADMIN) }

                floor.members shouldBe members
                shouldThrow<UnknownMember> {
                    tenant.acting { changeManaged(floor.id, null, null, listOf(MemberEdit.Add(setOf(UUID.randomUUID()))), ADMIN) }
                }
            }
        }

        test("a change needs the version read, and one that changes nothing writes nothing") {
            Grouping().run {
                val tenant = tenant()
                val sales = tenant.acting { create("Sales", null, ADMIN) }
                audit.changes.clear()

                tenant.acting { change(sales, "Sales", "", 0, ADMIN) } shouldBe 0
                audit.changes.shouldBeEmpty()
                tenant.acting { change(sales, "Sales", "All of us", 0, ADMIN) } shouldBe 1
                shouldThrow<VersionConflictException> { tenant.acting { change(sales, "Selling", null, 0, ADMIN) } }

                tenant.acting { group(sales) }.shouldNotBeNull().run { listOf(name, description, version) } shouldBe
                    listOf("Sales", "All of us", 1L)
            }
        }

        test("a name or a description that nobody can read is refused") {
            Grouping().run {
                val tenant = tenant()

                listOf("", "  ", "a".repeat(201), "Sa\nles").forEach { name ->
                    shouldThrow<InvalidGroup> { tenant.acting { create(name, null, ADMIN) } }
                }
                listOf("a".repeat(501), "a\u0000").forEach { text ->
                    shouldThrow<InvalidGroup> { tenant.acting { create("Sales", text, ADMIN) } }
                }

                tenant.acting { groups() }.shouldBeEmpty()
            }
        }

        test("members join and leave once, and only what changed is recorded") {
            Grouping().run {
                val tenant = tenant()
                val (ada, bob) = listOf("ada", "bob").map { tenant.user(it) }
                val sales = tenant.acting { create("Sales", null, ADMIN) }
                audit.changes.clear()

                repeat(2) { tenant.acting { addMembers(sales, listOf(ada, bob, ada), ADMIN) } }
                repeat(2) { tenant.acting { removeMembers(sales, listOf(bob), ADMIN) } }

                tenant.acting { members(sales, null, 10) }.map { it.id } shouldBe listOf(ada)
                tenant.acting { groupsOf(ada) } shouldBe mapOf(sales to "Sales")
                tenant.acting { groupsOf(bob) } shouldBe emptyMap()
                audit.changes.map { it.action } shouldBe listOf("group.member_added", "group.member_added", "group.member_removed")
            }
        }

        test("an unknown user leaves everyone of the list out, and an unknown group takes nobody") {
            Grouping().run {
                val tenant = tenant()
                val ada = tenant.user("ada")
                val sales = tenant.acting { create("Sales", null, ADMIN) }

                shouldThrow<UserNotFound> { tenant.acting { addMembers(sales, listOf(ada, UUID.randomUUID()), ADMIN) } }
                shouldThrow<GroupNotFound> { tenant.acting { addMembers(UUID.randomUUID(), listOf(ada), ADMIN) } }
                shouldThrow<GroupNotFound> { tenant.acting { removeMembers(UUID.randomUUID(), listOf(ada), ADMIN) } }
                shouldThrow<GroupNotFound> { tenant.acting { members(UUID.randomUUID(), null, 10) } }

                tenant.acting { groupsOf(ada) } shouldBe emptyMap()
            }
        }

        test("the pages of members together show each one once") {
            Grouping().run {
                val tenant = tenant()
                val users = List(5) { tenant.user("user$it") }
                val sales = tenant.acting { create("Sales", null, ADMIN) }
                tenant.acting { addMembers(sales, users, ADMIN) }

                val first = tenant.acting { members(sales, null, 2) }.map { it.id }
                val second = tenant.acting { members(sales, first.last(), 2) }.map { it.id }
                val third = tenant.acting { members(sales, second.last(), 2) }.map { it.id }

                (first + second + third).toSet() shouldBe users.toSet()
                listOf(first, second, third).map { it.size } shouldBe listOf(2, 2, 1)
            }
        }

        test("a deleted group leaves its members, and an erased user leaves the group") {
            Grouping().run {
                val tenant = tenant()
                val (ada, bob) = listOf("ada", "bob").map { tenant.user(it) }
                val sales = tenant.acting { create("Sales", null, ADMIN) }
                val board = tenant.acting { create("Board", null, ADMIN) }
                tenant.acting { addMembers(sales, listOf(ada), ADMIN) }
                tenant.acting { addMembers(board, listOf(ada, bob), ADMIN) }

                tenant.acting { delete(sales, ADMIN) }
                TenantContext.with(tenant) { identity.eraseUser(bob, ADMIN) }

                TenantContext.with(tenant) { identity.user(ada) }.shouldNotBeNull()
                tenant.acting { group(sales) }.shouldBeNull()
                tenant.acting { groupsOf(ada) } shouldBe mapOf(board to "Board")
                tenant.acting { members(board, null, 10) }.map { it.id } shouldContainExactly listOf(ada)
                shouldThrow<GroupNotFound> { tenant.acting { delete(sales, ADMIN) } }
            }
        }

        test("a tenant has no more than 1,000 groups") {
            Grouping().run {
                val tenant = tenant()
                sql.update(
                    "INSERT INTO ${tenant.table("groups")} (id, name, created_at) " +
                        "SELECT gen_random_uuid(), 'group ' || g, now() FROM generate_series(1, 999) g",
                )

                tenant.acting { create("The last", null, ADMIN) }
                shouldThrow<TooManyGroups> { tenant.acting { create("One more", null, ADMIN) } }
            }
        }
    })
