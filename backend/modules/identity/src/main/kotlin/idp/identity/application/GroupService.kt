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
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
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
private const val MAX_MEMBERS = 5_000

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
    val managed: Boolean = false,
)

/** A group as the directory that manages it sees it. [members] is null when nobody asked for them. */
class DirectoryGroup(
    val id: UUID,
    val name: String,
    val externalId: String?,
    val members: Set<UUID>?,
    val version: Long,
)

/** One step of a change of the members, taken in the order the directory gave them. */
sealed interface MemberEdit {
    data class Add(
        val userIds: Set<UUID>,
    ) : MemberEdit

    data class Remove(
        val userIds: Set<UUID>,
    ) : MemberEdit

    data class Replace(
        val userIds: Set<UUID>,
    ) : MemberEdit
}

class UnknownMember : DomainRuleViolation("A member is no user of the tenant, or has no email a directory could know them by")

class TooManyMembers : DomainRuleViolation("A directory sets at most $MAX_MEMBERS members in one call")

/** Groups of users. What a group gives access to is up to `federation`. */
class GroupService(
    private val transaction: TenantTransaction,
    private val audit: AuditLog,
    private val clock: Clock = Clock.systemUTC(),
    private val outbox: OutboxPublisher = OutboxPublisher(clock),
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
            val group = load(dsl, id).apply { ensureFree() }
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
            val group = load(dsl, id).apply { ensureFree() }
            remove(dsl, group)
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
            load(dsl, id).ensureFree()
            val joined =
                userIds.distinct().filter { userId ->
                    users.find(dsl, userId) ?: throw UserNotFound(userId)
                    members.add(dsl, id, userId, clock.instant())
                }
            joined.forEach { recordMember(MEMBER_ADDED, id, it, actor, ip) }
            if (joined.isNotEmpty()) announceMembers(dsl, id)
        }
    }

    fun removeMembers(
        id: UUID,
        userIds: Collection<UUID>,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            load(dsl, id).ensureFree()
            val left = userIds.distinct().filter { members.delete(dsl, id, it) }
            left.forEach { recordMember(MEMBER_REMOVED, id, it, actor, ip) }
            if (left.isNotEmpty()) announceMembers(dsl, id)
        }
    }

    fun groups(): List<GroupView> = transaction.execute { dsl -> groups.all(dsl).map { (group, count) -> group.view(count) } }

    fun count(): Int = transaction.execute { dsl -> groups.count(dsl) }

    /** Those of [ids] the tenant still has. */
    fun names(ids: Collection<UUID>): Map<UUID, String> =
        if (ids.isEmpty()) emptyMap() else transaction.execute { dsl -> groups.names(dsl, ids) }

    fun group(id: UUID): GroupView? = transaction.execute { dsl -> groups.find(dsl, id)?.view(members.count(dsl, id)) }

    /** Up to [limit] members by ID, from after [after]. */
    fun members(
        id: UUID,
        after: UUID?,
        limit: Int,
    ): List<UserView> =
        transaction.execute { dsl ->
            load(dsl, id)
            members
                .page(
                    dsl,
                    id,
                    after,
                    limit,
                ).mapNotNull { users.find(dsl, it)?.run { UserView(this.id, role, status, version, directoryState) } }
        }

    /** Everybody in at least one of the groups. */
    fun membersOf(groupIds: Collection<UUID>): Set<UUID> = transaction.execute { dsl -> members.of(dsl, groupIds) }

    /** The name of each group of the user, by ID. */
    fun groupsOf(userId: UUID): Map<UUID, String> = transaction.execute { dsl -> members.groupsOf(dsl, userId) }

    /** Refused when the tenant has a group of that name, also one an admin made: its services would come along with the name. */
    fun createManaged(
        name: String,
        externalId: String?,
        userIds: Set<UUID>,
        actor: Actor,
        ip: String? = null,
    ): DirectoryGroup {
        val group = Group.of(UUID.randomUUID(), name, description = null, externalId = externalId, managed = true)
        return transaction.execute { dsl ->
            if (groups.count(dsl) >= MAX_GROUPS) throw TooManyGroups()
            if (!groups.add(dsl, group, clock.instant())) throw GroupNameTaken()
            record(CREATED, group, actor, ip)
            edit(dsl, group.id, listOf(MemberEdit.Add(userIds)), actor, ip)
            group.managed(members.of(dsl, group.id))
        }
    }

    /** What is null stays. Members that are there already are not recorded again, so a repeat writes nothing. */
    fun changeManaged(
        id: UUID,
        name: String?,
        externalId: String?,
        edits: List<MemberEdit>,
        actor: Actor,
        ip: String? = null,
    ): DirectoryGroup =
        transaction.execute { dsl ->
            val group = loadManaged(dsl, id)
            val changed = Group.of(id, name ?: group.name, group.description, group.version, externalId ?: group.externalId, managed = true)
            val version =
                if (changed.saysTheSameAs(group)) {
                    group.version
                } else {
                    if (groups.holdsName(dsl, changed.name, except = id)) throw GroupNameTaken()
                    groups.save(dsl, changed).also { record(CHANGED, changed, actor, ip) }
                }
            edit(dsl, id, edits, actor, ip)
            DirectoryGroup(id, changed.name, changed.externalId, members.of(dsl, id), version)
        }

    fun deleteManaged(
        id: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val group = loadManaged(dsl, id)
            remove(dsl, group)
            record(DELETED, group, actor, ip)
        }
    }

    /** Null for a group no directory manages. */
    fun managedGroup(
        id: UUID,
        withMembers: Boolean,
    ): DirectoryGroup? =
        transaction.execute { dsl ->
            groups.find(dsl, id)?.takeIf { it.managed }?.let { it.managed(if (withMembers) members.of(dsl, id) else null) }
        }

    fun managedByName(name: String): List<DirectoryGroup> =
        transaction.execute { dsl -> listOfNotNull(groups.findManagedByName(dsl, name)?.managed(members = null)) }

    fun managedByExternalId(externalId: String): List<DirectoryGroup> =
        transaction.execute { dsl -> groups.findManagedByExternalId(dsl, externalId).map { it.managed(members = null) } }

    /** The groups a directory manages, from [offset] and without their members, and how many there are. */
    fun managed(
        offset: Int,
        limit: Int,
    ): Pair<List<DirectoryGroup>, Int> =
        transaction.execute { dsl -> groups.managed(dsl, offset, limit).map { it.managed(members = null) } to groups.countManaged(dsl) }

    /** Reads both sides once and writes the difference, so a large group whose members hardly changed costs little. */
    private fun edit(
        dsl: DSLContext,
        id: UUID,
        edits: List<MemberEdit>,
        actor: Actor,
        ip: String?,
    ) {
        val before = members.of(dsl, id)
        val after =
            edits.fold(before) { now, edit ->
                when (edit) {
                    is MemberEdit.Add -> now + edit.userIds
                    is MemberEdit.Remove -> now - edit.userIds
                    is MemberEdit.Replace -> edit.userIds
                }
            }
        val joining = after - before
        if (joining.size > MAX_MEMBERS) throw TooManyMembers()
        if (users.presentWithEmail(dsl, joining).size != joining.size) throw UnknownMember()
        joining.forEach { if (members.add(dsl, id, it, clock.instant())) recordMember(MEMBER_ADDED, id, it, actor, ip) }
        (before - after).forEach { if (members.delete(dsl, id, it)) recordMember(MEMBER_REMOVED, id, it, actor, ip) }
        if (after != before) announceMembers(dsl, id)
    }

    /** The group of that name, made when there is none. Null when the tenant can have no more. */
    internal fun ensureNamed(
        dsl: DSLContext,
        name: String,
        actor: Actor,
    ): Group? {
        groups.findByName(dsl, name)?.let { return it }
        if (groups.count(dsl) >= MAX_GROUPS) return null
        val group = Group.of(UUID.randomUUID(), name, description = null)
        if (!groups.add(dsl, group, clock.instant())) return groups.findByName(dsl, name)
        record(CREATED, group, actor, ip = null)
        return group
    }

    /** False for a member. The caller announces the group once, after everybody it brings. */
    internal fun join(
        dsl: DSLContext,
        groupId: UUID,
        userId: UUID,
        actor: Actor,
    ): Boolean =
        members.add(dsl, groupId, userId, clock.instant()).also { joined ->
            if (joined) recordMember(MEMBER_ADDED, groupId, userId, actor, ip = null)
        }

    internal fun announceMembers(
        dsl: DSLContext,
        groupId: UUID,
    ) = outbox.publish(dsl, NewEvent(GroupEvents.AGGREGATE, groupId, 0, GroupEvents.MEMBERS_CHANGED))

    private fun remove(
        dsl: DSLContext,
        group: Group,
    ) {
        val hadMembers = members.count(dsl, group.id) > 0
        groups.delete(dsl, group.id)
        if (hadMembers) announceMembers(dsl, group.id)
    }

    private fun loadManaged(
        dsl: DSLContext,
        id: UUID,
    ): Group = groups.find(dsl, id)?.takeIf { it.managed } ?: throw GroupNotFound(id)

    private fun Group.managed(members: Set<UUID>?) = DirectoryGroup(id, name, externalId, members, version)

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

    private fun Group.view(count: Int) = GroupView(id, name, description, count, version, managed)
}
