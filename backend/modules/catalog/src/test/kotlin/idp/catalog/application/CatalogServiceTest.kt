package idp.catalog.application

import idp.catalog.domain.PendingCatalogChangeExists
import idp.catalog.domain.ProductNameTaken
import idp.catalog.domain.StaleCatalogChange
import idp.sharedkernel.approval.ChangeNotDue
import idp.sharedkernel.approval.ChangeNotScheduled
import idp.sharedkernel.approval.ForbiddenChange
import idp.sharedkernel.approval.InvalidChange
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.scheduling.ScheduledOutcome
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier

private const val ENTITY_ID = "https://wiki.test/saml"
private const val IP = "198.51.100.7"
private val WIKI = ProductSettings("Wiki", "https://wiki.test/saml/acs")
private val MOVED = WIKI.copy(acsUrl = "https://wiki.test/v2/acs", attributes = setOf(ReleasedAttribute.EMAIL))
private val DAY: Duration = Duration.ofHours(24)
private val ALL: (String, Instant) -> Boolean = { _, _ -> true }

private fun operator() = Actor.Operator(UUID.randomUUID().toString())

private fun publicKey(): String {
    val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    return "-----BEGIN PUBLIC KEY-----\n${Base64.getEncoder().encodeToString(key.public.encoded)}\n-----END PUBLIC KEY-----"
}

private class Recorded : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = error("the catalog denies nothing itself")
}

private class Board(
    required: Int = 1,
) {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val audit = Recorded()
    val clock = MovableClock()
    val author = operator()
    val approver = operator()

    private fun service(
        role: String,
        required: Int,
    ) = CatalogService(PlatformTransaction(database.role(role)), audit, OutboxPublisher(clock), required, DAY, clock)

    val ops = service("ops_runtime", required)
    val worker = service("worker_runtime", required)

    fun workerNeeding(required: Int) = service("worker_runtime", required)

    fun approve(
        id: UUID,
        by: Actor.Operator = approver,
    ) = ops.approveChange(id, by, IP, ALL)

    fun version(id: UUID) = sql.queryForObject("SELECT version FROM platform.catalog_changes WHERE id = ?", Long::class.java, id)!!

    fun apply(
        id: UUID,
        counts: (String, Instant) -> Boolean = ALL,
    ) = worker.applyScheduled(id, version(id), counts)

    /** Approved and applied once its delay is over. */
    fun carryOut(id: UUID): ScheduledOutcome {
        approve(id)
        clock.offset += DAY
        return apply(id)
    }

    fun registered(
        settings: ProductSettings = WIKI,
        entityId: String = ENTITY_ID,
        key: String? = null,
    ): ProductView {
        carryOut(ops.submitRegister(entityId, settings, key, author)) shouldBe ScheduledOutcome.APPLIED
        return ops.products().single { it.entityId == entityId }
    }

    fun change(id: UUID) = ops.change(id).shouldNotBeNull()

    fun product(id: UUID) = ops.product(id).shouldNotBeNull()

    fun alerts(): List<String> =
        sql
            .queryForList(
                "SELECT payload->>'fact' || ' ' || (payload->>'kind') FROM platform.outbox WHERE event_type = ? ORDER BY created_at, id",
                String::class.java,
                CatalogEvents.ALERT,
            ).filterNotNull()

    fun actions() = audit.changes.map { it.action }
}

class CatalogServiceTest :
    FunSpec({
        context("registering a product") {
            test("waits for an approval and a day, then the product is there") {
                Board().run {
                    val id = ops.submitRegister(ENTITY_ID, WIKI, publicKey(), author, IP)

                    change(id).run {
                        kind shouldBe "REGISTER"
                        status shouldBe "PENDING"
                        seen.shouldBeNull()
                        wanted shouldBe WIKI
                        kid.shouldNotBeNull()
                    }
                    approve(id)
                    change(id).status shouldBe "SCHEDULED"
                    ops.products().shouldBeEmpty()
                    shouldThrow<ChangeNotDue> { apply(id) }

                    clock.offset += DAY
                    apply(id) shouldBe ScheduledOutcome.APPLIED

                    ops.products().single().run {
                        entityId shouldBe ENTITY_ID
                        settings shouldBe WIKI
                        keys.map { it.kid } shouldBe listOf(change(id).kid)
                        suspendedAt.shouldBeNull()
                        version shouldBe 0
                    }
                    change(id).status shouldBe "APPROVED"
                    alerts() shouldContainExactly listOf("SCHEDULED REGISTER", "APPLIED REGISTER")
                    actions() shouldContainExactly
                        listOf(
                            "catalog_change.submitted",
                            "catalog_change.approved",
                            "catalog_change.scheduled",
                            "catalog.product_registered",
                            "catalog_change.applied",
                        )
                }
            }

            test("needs no key") {
                Board().run { registered().keys.shouldBeEmpty() }
            }

            test("keeps every setting") {
                Board().run {
                    val all =
                        WIKI.copy(
                            attributes = ReleasedAttribute.entries.toSet(),
                            signedPart = SignedPart.BOTH,
                            signatureAlgorithm = SignatureAlgorithm.RSA_SHA256,
                        )
                    registered(all).settings shouldBe all
                }
            }

            test("is refused with a name or entity ID that a product or a waiting change holds") {
                Board().run {
                    ops.submitRegister(ENTITY_ID, WIKI, null, author)
                    shouldThrow<ProductNameTaken> { ops.submitRegister("https://other.test", WIKI.copy(name = "WIKI"), null, author) }
                    shouldThrow<ProductNameTaken> { ops.submitRegister(ENTITY_ID, WIKI.copy(name = "Other"), null, author) }
                }
                Board().run {
                    registered()
                    shouldThrow<ProductNameTaken> { ops.submitRegister("https://other.test", WIKI.copy(name = "wiki"), null, author) }
                    shouldThrow<ProductNameTaken> { ops.submitRegister(ENTITY_ID, WIKI.copy(name = "Other"), null, author) }
                }
            }

            test("is refused with settings, an entity ID or a key that are not valid") {
                Board().run {
                    shouldThrow<InvalidProduct> { ops.submitRegister(ENTITY_ID, WIKI.copy(acsUrl = "http://wiki.test"), null, author) }
                    shouldThrow<InvalidProduct> { ops.submitRegister("a b", WIKI, null, author) }
                    shouldThrow<InvalidProduct> { ops.submitRegister(ENTITY_ID, WIKI, "a key", author) }
                    ops.changes(null).shouldBeEmpty()
                }
            }

            test("fails when another product took the key meanwhile, and leaves nothing behind") {
                Board().run {
                    val key = publicKey()
                    val late = ops.submitRegister("https://late.test", WIKI.copy(name = "Late"), key, author)
                    registered(key = key)

                    carryOut(late) shouldBe ScheduledOutcome.FAILED

                    change(late).failure shouldBe "Change $late no longer applies: a product holds the key already"
                    ops.products().map { it.settings.name } shouldBe listOf("Wiki")
                    alerts().last() shouldBe "FAILED REGISTER"
                }
            }
        }

        context("changing a product") {
            test("shows what changes and moves the version") {
                Board().run {
                    val product = registered()
                    val id = ops.submitUpdate(product.id, MOVED, resume = false, author)

                    change(id).seen shouldBe WIKI
                    change(id).wanted shouldBe MOVED
                    product(product.id).settings shouldBe WIKI
                    carryOut(id) shouldBe ScheduledOutcome.APPLIED

                    product(product.id).settings shouldBe MOVED
                    product(product.id).version shouldBe 1
                }
            }

            test("sets a SCIM URL, moves it and takes it away") {
                Board().run {
                    val product = registered()
                    listOf("https://wiki.test/scim", "https://wiki.test/scim/v2", null).forEach { url ->
                        val id = ops.submitUpdate(product.id, WIKI.copy(scimUrl = url), resume = false, author)
                        change(id).wanted?.scimUrl shouldBe url

                        carryOut(id) shouldBe ScheduledOutcome.APPLIED

                        product(product.id).settings.scimUrl shouldBe url
                    }
                }
            }

            test("submitted by a release that knew no SCIM URL still applies") {
                Board().run {
                    val product = registered()
                    val id = ops.submitUpdate(product.id, MOVED, resume = false, author)
                    sql.update("UPDATE platform.catalog_changes SET wanted = wanted - 'scimUrl', seen = seen - 'scimUrl' WHERE id = ?", id)

                    change(id).wanted shouldBe MOVED
                    carryOut(id) shouldBe ScheduledOutcome.APPLIED

                    product(product.id).settings shouldBe MOVED
                }
            }

            test("is refused when it changes nothing, while one waits, and for an unknown product") {
                Board().run {
                    val product = registered()
                    shouldThrow<InvalidChange> { ops.submitUpdate(product.id, WIKI.copy(name = " Wiki "), resume = false, author) }
                    ops.submitUpdate(product.id, MOVED, resume = false, author)
                    shouldThrow<PendingCatalogChangeExists> { ops.submitUpdate(product.id, MOVED, resume = false, author) }
                    shouldThrow<ProductNotFound> { ops.submitUpdate(UUID.randomUUID(), MOVED, resume = false, author) }
                }
            }

            test("is refused with the name of another product, at the submit, at the approval and at its time") {
                Board().run {
                    val wiki = registered()
                    val other = registered(WIKI.copy(name = "Other"), "https://other.test")
                    shouldThrow<ProductNameTaken> { ops.submitUpdate(other.id, WIKI, resume = false, author) }

                    val pending = ops.submitUpdate(other.id, WIKI.copy(name = "Third"), resume = false, author)
                    val scheduled = ops.submitUpdate(wiki.id, WIKI.copy(name = "Third"), resume = false, author).also { approve(it) }
                    clock.offset += DAY
                    apply(scheduled) shouldBe ScheduledOutcome.APPLIED
                    shouldThrow<StaleCatalogChange> { approve(pending) }
                    change(pending).status shouldBe "PENDING"
                }
            }

            test("fails when the settings changed since the submit") {
                Board().run {
                    val product = registered()
                    val id = ops.submitUpdate(product.id, MOVED, resume = false, author).also { approve(it) }
                    sql.update("UPDATE platform.catalog_products SET version = version + 1 WHERE id = ?", product.id)
                    clock.offset += DAY

                    apply(id) shouldBe ScheduledOutcome.FAILED

                    change(id).failure shouldBe "Change $id no longer applies: the product changed since"
                    product(product.id).settings shouldBe WIKI
                }
            }
        }

        context("the keys of a product") {
            test("a second key joins, a third is refused, and revoking one makes room at once") {
                Board().run {
                    val product = registered(key = publicKey())
                    carryOut(ops.submitAddKey(product.id, publicKey(), author)) shouldBe ScheduledOutcome.APPLIED
                    val keys = product(product.id).keys.map { it.kid }
                    keys.size shouldBe 2
                    shouldThrow<ForbiddenChange> { ops.submitAddKey(product.id, publicKey(), author) }

                    ops.revokeKey(product.id, keys.first(), approver, IP)

                    product(product.id).keys.map { it.kid } shouldBe listOf(keys.last())
                    alerts().last() shouldBe "KEY_REVOKED REVOKE_KEY"
                    audit.changes.last().run {
                        action shouldBe "catalog.product_key_revoked"
                        details shouldBe mapOf("kid" to keys.first())
                        actor shouldBe approver
                    }
                    ops.submitAddKey(product.id, publicKey(), author)
                }
            }

            test("the same key twice is refused, and an unknown one is not revoked") {
                Board().run {
                    val key = publicKey()
                    val product = registered(key = key)
                    shouldThrow<ForbiddenChange> { ops.submitAddKey(product.id, key, author) }
                    shouldThrow<ProductKeyNotFound> { ops.revokeKey(product.id, "unknown", approver) }
                    shouldThrow<ProductNotFound> { ops.revokeKey(UUID.randomUUID(), product.keys.single().kid, approver) }
                }
            }

            test("the last key goes too") {
                Board().run {
                    val product = registered(key = publicKey())
                    ops.revokeKey(product.id, product.keys.single().kid, approver)
                    product(product.id).keys.shouldBeEmpty()
                }
            }

            test("a revoked key leaves a waiting correction standing") {
                Board().run {
                    val product = registered(key = publicKey())
                    val id = ops.submitUpdate(product.id, MOVED, resume = false, author)
                    ops.revokeKey(product.id, product.keys.single().kid, approver)
                    carryOut(id) shouldBe ScheduledOutcome.APPLIED
                }
            }
        }

        context("stopping a product") {
            test("takes one operator and no delay, and only once") {
                Board().run {
                    val product = registered()

                    ops.suspendProduct(product.id, approver, IP)
                    val since = product(product.id).suspendedAt.shouldNotBeNull()
                    ops.suspendProduct(product.id, author, IP)

                    product(product.id).suspendedAt shouldBe since
                    actions().count { it == "catalog.product_suspended" } shouldBe 1
                    alerts().count { it == "SUSPENDED SUSPEND" } shouldBe 1
                    shouldThrow<ProductNotFound> { ops.suspendProduct(UUID.randomUUID(), approver) }
                }
            }

            test("ends with a correction in one change, or without one") {
                listOf(MOVED, WIKI).forEach { settings ->
                    Board().run {
                        val product = registered()
                        shouldThrow<ForbiddenChange> { ops.submitUpdate(product.id, settings, resume = true, author) }
                        ops.suspendProduct(product.id, approver)

                        val id = ops.submitUpdate(product.id, settings, resume = true, author)
                        product(product.id).suspendedAt.shouldNotBeNull()
                        carryOut(id) shouldBe ScheduledOutcome.APPLIED

                        product(product.id).suspendedAt.shouldBeNull()
                        product(product.id).settings shouldBe settings
                        alerts().last() shouldBe "APPLIED RESUME"
                    }
                }
            }

            test("outlasts a correction that does not ask to end it") {
                Board().run {
                    val product = registered()
                    val id = ops.submitUpdate(product.id, MOVED, resume = false, author)
                    ops.suspendProduct(product.id, approver)
                    carryOut(id) shouldBe ScheduledOutcome.APPLIED
                    product(product.id).suspendedAt.shouldNotBeNull()
                }
            }
        }

        context("deciding a change") {
            test("two approvals of two operators who are not the author") {
                Board(required = 2).run {
                    val id = ops.submitRegister(ENTITY_ID, WIKI, null, author)
                    shouldThrow<ForbiddenChange> { approve(id, author) }
                    approve(id)
                    shouldThrow<ForbiddenChange> { approve(id) }
                    change(id).status shouldBe "PENDING"
                    approve(id, operator())
                    change(id).status shouldBe "SCHEDULED"
                }
            }

            test("an approval that counts no more leaves the change short, before and at its time") {
                Board(required = 2).run {
                    val id = ops.submitRegister(ENTITY_ID, WIKI, null, author)
                    approve(id)
                    val left: (String, Instant) -> Boolean = { name, _ -> name != approver.name }
                    ops.approveChange(id, operator(), counts = left)
                    change(id).status shouldBe "PENDING"

                    approve(id, operator())
                    clock.offset += DAY
                    workerNeeding(3).applyScheduled(id, version(id), left) shouldBe ScheduledOutcome.FAILED
                    change(id).failure shouldBe "Change $id holds 2 of the 3 approvals it needs"
                    ops.products().shouldBeEmpty()
                }
            }

            test("a veto stops it for good, by its author too") {
                Board().run {
                    val id = ops.submitRegister(ENTITY_ID, WIKI, null, author)
                    shouldThrow<ChangeNotScheduled> { ops.vetoChange(id, "no", author) }
                    approve(id)
                    val version = version(id)
                    ops.vetoChange(id, " wrong address ", author, IP)

                    val vetoed = change(id)
                    vetoed.status shouldBe "VETOED"
                    vetoed.vetoReason shouldBe "wrong address"
                    vetoed.vetoedBy.toString() shouldBe author.name
                    clock.offset += DAY
                    worker.applyScheduled(id, version, ALL) shouldBe ScheduledOutcome.SKIPPED
                    ops.products().shouldBeEmpty()
                    audit.changes.none { "wrong address" in it.details.values.joinToString() } shouldBe true
                    ops.submitRegister(ENTITY_ID, WIKI, null, author)
                }
            }

            test("a rejection is for the others, a cancellation for the author") {
                Board().run {
                    val rejected = ops.submitRegister(ENTITY_ID, WIKI, null, author)
                    shouldThrow<ForbiddenChange> { ops.rejectChange(rejected, "no", author) }
                    ops.rejectChange(rejected, "no", approver)
                    change(rejected).status shouldBe "REJECTED"

                    val cancelled = ops.submitRegister(ENTITY_ID, WIKI, null, author)
                    shouldThrow<ForbiddenChange> { ops.cancelChange(cancelled, approver) }
                    ops.cancelChange(cancelled, author)
                    ops.changes("CANCELLED").map { it.id } shouldBe listOf(cancelled)
                    ops.changes(null).size shouldBe 2
                    shouldThrow<InvalidChange> { ops.changes("cancelled") }
                }
            }

            test("a second delivery does nothing") {
                Board().run {
                    val id = ops.submitRegister(ENTITY_ID, WIKI, null, author).also { approve(it) }
                    val version = version(id)
                    clock.offset += DAY
                    worker.applyScheduled(id, version, ALL) shouldBe ScheduledOutcome.APPLIED
                    worker.applyScheduled(id, version, ALL) shouldBe ScheduledOutcome.SKIPPED
                    ops.products().size shouldBe 1
                }
            }

            test("of two approvals at once that would both schedule it, one holds") {
                Board().run {
                    val id = ops.submitRegister(ENTITY_ID, WIKI, null, author)
                    val start = CyclicBarrier(2)
                    val results =
                        List(2) {
                            CompletableFuture.supplyAsync {
                                start.await()
                                runCatching { approve(id, operator()) }
                            }
                        }.map { it.join() }
                    val refused = results.mapNotNull { it.exceptionOrNull() }
                    refused.all { it is VersionConflictException || it is ForbiddenChange } shouldBe true
                    results.count { it.isSuccess } shouldBe 1
                    change(id).approvals.size shouldBe 1
                }
            }

            test("a run of the CLI is no operator") {
                Board().run {
                    val cli = Actor.Operator("arn:aws:sts::123456789012:assumed-role/idp-cli/0123456789abcdef")
                    val product = registered()
                    shouldThrow<ForbiddenChange> { ops.submitRegister("https://other.test", WIKI.copy(name = "Other"), null, cli) }
                    shouldThrow<ForbiddenChange> { ops.suspendProduct(product.id, cli) }
                    shouldThrow<ForbiddenChange> { ops.revokeKey(product.id, "any", cli) }
                }
            }

            test("an unknown change is not found") {
                Board().run {
                    ops.change(UUID.randomUUID()).shouldBeNull()
                    shouldThrow<CatalogChangeNotFound> { approve(UUID.randomUUID()) }
                    shouldThrow<CatalogChangeNotFound> { ops.vetoChange(UUID.randomUUID(), "no", author) }
                }
            }
        }

        test("a service without an approval or with a negative delay does not start") {
            val transaction = PlatformTransaction(TestDatabase.migrated().role("ops_runtime"))
            shouldThrow<IllegalArgumentException> { CatalogService(transaction, Recorded(), OutboxPublisher(), 0, DAY) }
            shouldThrow<IllegalArgumentException> { CatalogService(transaction, Recorded(), OutboxPublisher(), 1, DAY.negated()) }
        }
    })
