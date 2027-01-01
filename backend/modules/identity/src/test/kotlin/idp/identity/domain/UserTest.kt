package idp.identity.domain

import idp.identity.application.DirectoryState
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserRole.TENANT_ADMIN
import idp.sharedkernel.security.UserRole.USER
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.security.UserStatus.ACTIVE
import idp.sharedkernel.security.UserStatus.BLOCKED
import idp.sharedkernel.security.UserStatus.INVITED
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.UUID

private val EMAIL = SealedLogin(byteArrayOf(1), byteArrayOf(2))
private val USERNAME = SealedLogin(byteArrayOf(5), byteArrayOf(6))

private fun user(
    status: UserStatus = ACTIVE,
    role: UserRole = USER,
    accepted: Boolean = status != INVITED,
) = User(UUID.randomUUID(), EMAIL, null, role, status, version = 0, accepted)

class UserTest :
    FunSpec({
        context("a new user") {
            test("waits for the invitation with the given role") {
                val user = User.invited(UUID.randomUUID(), EMAIL, null, TENANT_ADMIN)

                user.status shouldBe INVITED
                user.role shouldBe TENANT_ADMIN
                user.version shouldBe 0
            }

            test("becomes active by accepting") {
                user(INVITED).apply { activate() }.status shouldBe ACTIVE
            }
        }

        context("a new invitation") {
            test("takes any user back to an invited admin") {
                listOf(INVITED, ACTIVE, BLOCKED).forEach { status ->
                    val user = user(status, USER).apply { reinvite() }

                    user.status shouldBe INVITED
                    user.role shouldBe TENANT_ADMIN
                }
            }
        }

        context("the email") {
            test("changes together with its index") {
                val changed = SealedLogin(byteArrayOf(3), byteArrayOf(4))

                user().apply { changeEmail(changed) }.email shouldBe changed
            }

            test("stays with an account that began with one, also after a change") {
                val changed = SealedLogin(byteArrayOf(3), byteArrayOf(4))
                val user = user().apply { changeUsername(USERNAME) }

                shouldThrow<EmailNotRemovable> { user.removeEmail() }
                user.changeEmail(changed)
                shouldThrow<EmailNotRemovable> { user.removeEmail() }
                user.email shouldBe changed
            }
        }

        context("a user without an email") {
            fun nameless(status: UserStatus = ACTIVE) = User(UUID.randomUUID(), null, USERNAME, USER, status, version = 0)

            test("never becomes an admin") {
                val user = nameless()

                shouldThrow<EmailRequired> { user.changeRole(TENANT_ADMIN, otherActiveAdmins = 1) }
                user.role shouldBe USER
                shouldThrow<EmailRequired> { User.invited(UUID.randomUUID(), null, USERNAME, TENANT_ADMIN) }
            }

            test("becomes one once there is an email") {
                nameless().apply { changeEmail(EMAIL) }.apply { changeRole(TENANT_ADMIN, otherActiveAdmins = 1) }.role shouldBe TENANT_ADMIN
            }

            test("loses an email that came later, and gets another one in the same way") {
                val user = nameless().apply { changeEmail(EMAIL) }
                user.emailAdded shouldBe true

                user.removeEmail()

                user.email shouldBe null
                user.emailAdded shouldBe false
                shouldThrow<EmailNotRemovable> { user.removeEmail() }
                user.apply { changeEmail(EMAIL) }.emailAdded shouldBe true
            }

            test("still began without one after the added email changed") {
                val changed = SealedLogin(byteArrayOf(3), byteArrayOf(4))

                nameless().apply { changeEmail(EMAIL) }.apply { changeEmail(changed) }.emailAdded shouldBe true
            }

            test("keeps the email that is the only login, that an admin needs or that a directory gives") {
                fun added() = nameless().apply { changeEmail(EMAIL) }

                shouldThrow<LoginRequired> { added().apply { changeUsername(null) }.removeEmail() }
                shouldThrow<EmailRequired> { added().apply { changeRole(TENANT_ADMIN, otherActiveAdmins = 1) }.removeEmail() }
                shouldThrow<DirectoryDecides> { added().apply { activateByDirectory() }.removeEmail() }
            }

            test("keeps a username, as nothing else is left to sign in with") {
                shouldThrow<LoginRequired> { nameless().changeUsername(null) }
            }
        }

        context("a username") {
            test("is given to a user with an email, and taken away again") {
                val user = user().apply { changeUsername(USERNAME) }
                user.username shouldBe USERNAME

                user.apply { changeUsername(null) }.username shouldBe null
            }

            test("stays as it is while a directory manages the user") {
                val user = user().apply { activateByDirectory() }

                shouldThrow<DirectoryDecides> { user.changeUsername(USERNAME) }
            }
        }

        context("a directory") {
            test("blocks an active user and lets them back") {
                val user = user(ACTIVE)

                user.deactivateByDirectory(otherActiveAdmins = 0) shouldBe true
                user.run { listOf(status, directoryState, blockedByDirectory) } shouldBe listOf(BLOCKED, DirectoryState.INACTIVE, true)
                user.deactivateByDirectory(otherActiveAdmins = 0) shouldBe false

                user.activateByDirectory() shouldBe true
                user.run { listOf(status, directoryState, blockedByDirectory) } shouldBe listOf(ACTIVE, DirectoryState.ACTIVE, false)
                user.activateByDirectory() shouldBe false
            }

            test("blocks an invited user, who returns to the invitation") {
                val user = user(INVITED).apply { deactivateByDirectory(otherActiveAdmins = 0) }

                user.status shouldBe BLOCKED
                user.apply { activateByDirectory() }.status shouldBe INVITED
            }

            test("does not undo a block by an admin, whichever came first") {
                val adminFirst = user(ACTIVE).apply { block(0) }
                adminFirst.deactivateByDirectory(0) shouldBe false
                adminFirst.activateByDirectory() shouldBe false
                adminFirst.status shouldBe BLOCKED

                val directoryFirst = user(ACTIVE).apply { deactivateByDirectory(0) }
                directoryFirst.block(0)
                directoryFirst.activateByDirectory() shouldBe false
                directoryFirst.status shouldBe BLOCKED
                directoryFirst.apply { unblock() }.status shouldBe ACTIVE
            }

            test("is not overruled by an admin while it says the user is gone, and is once it let go of them") {
                val gone = user(ACTIVE).apply { deactivateByDirectory(0) }
                shouldThrow<DirectoryDecides> { gone.unblock() }

                gone.releaseByDirectory(0) shouldBe false
                gone.managed shouldBe false
                gone.unblock()
                gone.run { listOf(status, directoryState, blockedByDirectory) } shouldBe listOf(ACTIVE, null, false)
            }

            test("cannot block the last admin, neither by deactivating nor by deleting") {
                val admin = user(ACTIVE, TENANT_ADMIN)

                shouldThrow<LastAdminRequired> { admin.deactivateByDirectory(otherActiveAdmins = 0) }
                shouldThrow<LastAdminRequired> { admin.releaseByDirectory(otherActiveAdmins = 0) }

                admin.run { listOf(status, directoryState) } shouldBe listOf(ACTIVE, null)
                admin.deactivateByDirectory(otherActiveAdmins = 1) shouldBe true
            }

            test("manages nobody the operator invited again as an admin") {
                val user = user(ACTIVE).apply { deactivateByDirectory(0) }.apply { reinvite() }

                user.run { listOf(status, directoryState, blockedByDirectory, accepted) } shouldBe listOf(INVITED, null, false, false)
            }
        }

        context("statuses") {
            test("an active user can be blocked and unblocked") {
                val user = user(ACTIVE)

                user.block(otherActiveAdmins = 0)
                user.status shouldBe BLOCKED

                user.unblock()
                user.status shouldBe ACTIVE
            }

            test("only an invited user accepts") {
                listOf(ACTIVE, BLOCKED).forEach { status ->
                    shouldThrow<ForbiddenUserChange> { user(status).activate() }
                }
            }

            test("only an active user is blocked") {
                listOf(INVITED, BLOCKED).forEach { status ->
                    shouldThrow<ForbiddenUserChange> { user(status).block(otherActiveAdmins = 1) }
                }
            }

            test("only a blocked user is unblocked") {
                listOf(INVITED, ACTIVE).forEach { status ->
                    shouldThrow<ForbiddenUserChange> { user(status).unblock() }
                }
            }
        }

        context("roles") {
            test("a user becomes an admin and back") {
                val user = user()

                user.changeRole(TENANT_ADMIN, otherActiveAdmins = 0)
                user.role shouldBe TENANT_ADMIN

                user.changeRole(USER, otherActiveAdmins = 1)
                user.role shouldBe USER
            }
        }

        context("the last admin") {
            test("cannot be blocked") {
                shouldThrow<LastAdminRequired> { user(ACTIVE, TENANT_ADMIN).block(otherActiveAdmins = 0) }
            }

            test("cannot be demoted") {
                shouldThrow<LastAdminRequired> { user(ACTIVE, TENANT_ADMIN).changeRole(USER, otherActiveAdmins = 0) }
            }

            test("cannot be deleted") {
                shouldThrow<LastAdminRequired> { user(ACTIVE, TENANT_ADMIN).ensureErasable(otherActiveAdmins = 0) }
            }

            test("an invited admin is the last one too, because nobody else can act") {
                shouldThrow<LastAdminRequired> { user(INVITED, TENANT_ADMIN).changeRole(USER, otherActiveAdmins = 0) }
                shouldThrow<LastAdminRequired> { user(INVITED, TENANT_ADMIN).ensureErasable(otherActiveAdmins = 0) }
            }

            test("another active admin lifts the rule") {
                user(ACTIVE, TENANT_ADMIN).apply { block(otherActiveAdmins = 1) }.status shouldBe BLOCKED
                user(ACTIVE, TENANT_ADMIN).apply { changeRole(USER, otherActiveAdmins = 1) }.role shouldBe USER
                shouldNotThrowAny { user(ACTIVE, TENANT_ADMIN).ensureErasable(otherActiveAdmins = 1) }
            }

            test("a blocked admin cannot act, so losing one is not losing the last") {
                user(BLOCKED, TENANT_ADMIN).apply { changeRole(USER, otherActiveAdmins = 0) }.role shouldBe USER
                shouldNotThrowAny { user(BLOCKED, TENANT_ADMIN).ensureErasable(otherActiveAdmins = 0) }
            }

            test("the rule does not touch a plain user") {
                user(ACTIVE, USER).apply { block(otherActiveAdmins = 0) }.status shouldBe BLOCKED
                shouldNotThrowAny { user(ACTIVE, USER).ensureErasable(otherActiveAdmins = 0) }
            }

            test("keeping the role is not a demotion") {
                shouldNotThrowAny { user(ACTIVE, TENANT_ADMIN).changeRole(TENANT_ADMIN, otherActiveAdmins = 0) }
            }
        }
    })
