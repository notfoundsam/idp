package idp.federation.application

import idp.federation.Federation
import idp.federation.IP
import idp.federation.subject
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.tenant.TenantContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.util.UUID

private const val ASSIGNED = "sp.user_assigned"
private const val UNASSIGNED = "sp.user_unassigned"

class ProductUsersTest :
    FunSpec({
        fun product(
            name: String,
            running: Boolean = true,
            id: UUID = UUID.randomUUID(),
        ) = ProductSp(id, "https://$name.test/saml", name, "https://$name.test/acs", emptyList(), false, SpSettings(), running)

        fun Federation.sync(
            tenant: TenantContext,
            vararg products: ProductSp,
        ) = tenant.acting { syncProducts({ products.toList() }) { _, _ -> } }

        test("a product is found while it runs, and its name also when it is stopped") {
            Federation().run {
                val tenant = tenant()
                val wiki = product("wiki")
                val board = product("board", running = false)
                sync(tenant, wiki, board)

                tenant.acting { runningProduct(wiki.productId) }.shouldNotBeNull()
                tenant.acting { runningProduct(board.productId) }.shouldBeNull()
                tenant.acting { runningProduct(UUID.randomUUID()) }.shouldBeNull()
                tenant.acting { productNames() } shouldBe mapOf(wiki.productId to "wiki", board.productId to "board")
            }
        }

        test("a user let in is assigned once, and has the NameID of a later login as the subject") {
            Federation().run {
                val tenant = tenant()
                val wiki = product("wiki")
                sync(tenant, wiki)
                val sp = tenant.acting { runningProduct(wiki.productId) }.shouldNotBeNull()
                val user = tenant.user()
                val actor = Actor.Product(wiki.productId)

                val subject = tenant.acting { admit(sp, user, actor, IP) }

                tenant.acting { admit(sp, user, actor, IP) } shouldBe subject
                tenant.acting { signIn(sp, user) }.subject.nameId shouldBe subject
                audit.of(ASSIGNED).single().run {
                    this.actor shouldBe actor
                    target shouldBe AuditTarget.user(user)
                    ip shouldBe IP
                }
            }
        }

        test("a user let go loses this product alone, and comes back under the same subject") {
            Federation().run {
                val tenant = tenant()
                val wiki = product("wiki")
                val board = product("board")
                sync(tenant, wiki, board)
                val sp = tenant.acting { runningProduct(wiki.productId) }.shouldNotBeNull()
                val other = tenant.acting { runningProduct(board.productId) }.shouldNotBeNull()
                val user = tenant.user()
                val actor = Actor.Product(wiki.productId)
                val subject = tenant.acting { admit(sp, user, actor) }
                tenant.acting { admit(other, user, Actor.Product(board.productId)) } shouldNotBe subject

                repeat(2) { tenant.acting { dismiss(sp, subject, actor) } }

                audit.of(UNASSIGNED) shouldHaveSize 1
                tenant.acting { assignmentsOf(user) } shouldBe listOf(other)
                tenant.acting { admit(sp, user, actor) } shouldBe subject
            }
        }

        test("the subject of another product is as unknown as one of nobody") {
            Federation().run {
                val tenant = tenant()
                val wiki = product("wiki")
                val board = product("board")
                sync(tenant, wiki, board)
                val sp = tenant.acting { runningProduct(wiki.productId) }.shouldNotBeNull()
                val other = tenant.acting { runningProduct(board.productId) }.shouldNotBeNull()
                val user = tenant.user()
                val subject = tenant.acting { admit(other, user, Actor.Product(board.productId)) }

                listOf(subject, "nobody", user.toString()).forEach {
                    shouldThrow<SubjectNotFound> { tenant.acting { dismiss(sp, it, Actor.Product(wiki.productId)) } }
                }

                tenant.acting { isAssigned(other, user) } shouldBe true
                audit.of(UNASSIGNED).shouldBeEmpty()
            }
        }
    })
