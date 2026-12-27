package idp.identity.application

import idp.identity.adapters.persistence.GroupMembers
import idp.identity.adapters.persistence.Groups
import idp.identity.adapters.persistence.Users
import idp.identity.domain.Group
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.time.Clock
import java.util.UUID

private const val CREATED = "group.created"
private const val CHANGED = "group.changed"
private const val DELETED = "group.deleted"
private const val MEMBER_ADDED = "group.member_added"
private const val MEMBER_REMOVED = "group.member_removed"
private const val NAME = "name"
private const val GROUPS_TABLE = "groups"

/** Every group of a tenant comes in one list. */
private const val MAX_GROUPS = 1_000

class GroupNotFound(
    id: UUID,
) : NotFound("No group $id")

class GroupNameTaken : Conflict("The tenant already has a group with this name")

class TooManyGroups : DomainRuleViolation("A tenant has at most $MAX_GROUPS groups")

class GroupView(
    val id: UUID,
    val name: String,
    val description: String?,
    val members: Int,
    val version: Long,
)

/** Groups of users. What a group gives access to is up to `federation`. */
class GroupService(
    private val transaction: TenantTransaction,
    private val audit: AuditLog,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val groups = Groups()
    private val members = GroupMembers()
    private val users = Users()

    fun create(
        name: String,
        description: String?,
        actor: Actor,
        ip: String? = null,
    ): UUID {
        val group = Group.of(UUID.randomUUID(), name, description)
        transaction.execute { dsl ->
            if (groups.count(dsl) >= MAX_GROUPS) throw TooManyGroups()
            if (!groups.add(dsl, group, clock.instant())) throw GroupNameTaken()
            record(CREATED, group, actor, ip)
        }
        return group.id
    }

    /** [version] is the one the caller read, so a change made meanwhile is not undone unseen. Returns the version after the change. */
    fun change(
        id: UUID,
        name: String,
        description: String?,
        version: Long,
        actor: Actor,
        ip: String? = null,
    ): Long =
        transaction.execute { dsl ->
            val group = load(dsl, id)
            if (version != group.version) throw VersionConflictException(GROUPS_TABLE, id, version)
            val changed = group.changed(name, description)
            if (changed.saysTheSameAs(group)) return@execute version
            if (groups.holdsName(dsl, changed.name, except = id)) throw GroupNameTaken()
            groups.save(dsl, changed).also { record(CHANGED, changed, actor, ip) }
        }

    /** The members lose what the group gave them, and stay. */
    fun delete(
        id: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val group = load(dsl, id)
            groups.delete(dsl, id)
            record(DELETED, group, actor, ip)
        }
    }

    /** All or nobody: a user who is not there leaves everyone of the list out. Records only who was not a member yet. */
    fun addMembers(
        id: UUID,
        userIds: Collection<UUID>,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            load(dsl, id)
            userIds.distinct().forEach { userId ->
                users.find(dsl, userId) ?: throw UserNotFound(userId)
                if (members.add(dsl, id, userId, clock.instant())) recordMember(MEMBER_ADDED, id, userId, actor, ip)
            }
        }
    }

    fun removeMembers(
        id: UUID,
        userIds: Collection<UUID>,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            load(dsl, id)
            userIds.distinct().forEach { userId ->
                if (members.delete(dsl, id, userId)) recordMember(MEMBER_REMOVED, id, userId, actor, ip)
            }
        }
    }

    fun groups(): List<GroupView> = transaction.execute { dsl -> groups.all(dsl).map { (group, count) -> group.view(count) } }

    fun group(id: UUID): GroupView? = transaction.execute { dsl -> groups.find(dsl, id)?.view(members.count(dsl, id)) }

    /** Up to [limit] members by ID, from after [after]. */
    fun members(
        id: UUID,
        after: UUID?,
        limit: Int,
    ): List<UserView> =
        transaction.execute { dsl ->
            load(dsl, id)
            members.page(dsl, id, after, limit).mapNotNull { users.find(dsl, it)?.run { UserView(this.id, role, status, version) } }
        }

    /** The name of each group of the user, by ID. */
    fun groupsOf(userId: UUID): Map<UUID, String> = transaction.execute { dsl -> members.groupsOf(dsl, userId) }

    private fun load(
        dsl: DSLContext,
        id: UUID,
    ): Group = groups.find(dsl, id) ?: throw GroupNotFound(id)

    private fun record(
        action: String,
        group: Group,
        actor: Actor,
        ip: String?,
    ) = audit.recordChange(AuditRecord(actor, action, AuditTarget.group(group.id), ip, mapOf(NAME to group.name)))

    private fun recordMember(
        action: String,
        groupId: UUID,
        userId: UUID,
        actor: Actor,
        ip: String?,
    ) = audit.recordChange(AuditRecord(actor, action, AuditTarget.user(userId), ip, mapOf("group_id" to groupId.toString())))

    private fun Group.view(count: Int) = GroupView(id, name, description, count, version)
}
