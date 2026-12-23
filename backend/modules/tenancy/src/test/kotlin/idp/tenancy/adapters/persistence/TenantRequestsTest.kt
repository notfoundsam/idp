package idp.tenancy.adapters.persistence

import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.domain.Approval
import idp.tenancy.domain.Creation
import idp.tenancy.domain.EntitlementChange
import idp.tenancy.domain.PendingRequestExists
import idp.tenancy.domain.Reinvite
import idp.tenancy.domain.RequestKind
import idp.tenancy.domain.RequestStatus
import idp.tenancy.domain.Subdomain
import idp.tenancy.domain.SubdomainTaken
import idp.tenancy.domain.TenantRequest
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.exception.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val ALL: (Approval) -> Boolean = { true }

private const val CONTACT = "first.admin@acme.example"
private val NOW: Instant = Instant.parse("2026-12-22T10:00:00.123456Z")
private val FREE = Entitlements(Plan.FREE)
private val DELAY: Duration = Duration.ofHours(24)
private val TARGET = Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN, Feature.GROUPS), mapOf(Limit.MAX_USERS to 5))

private class Requests {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val ops = PlatformTransaction(database.pooled("ops_runtime"))
    val worker = PlatformTransaction(database.pooled("worker_runtime"))
    val requests = TenantRequests()

    private val root = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val cipher = FieldCipher.platform(root, root.createKey("requests-${UUID.randomUUID()}"))

    fun tenant(): UUID =
        UUID.randomUUID().also { sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'Acme', 'ACTIVE')", it) }

    fun creation(
        subdomain: String = "acme",
        createdAt: Instant = NOW,
    ) = TenantRequest.creation(
        UUID.randomUUID(),
        "alice",
        "Acme",
        "CRM-42",
        Subdomain.chosen(subdomain),
        CONTACT,
        TARGET,
        cipher,
        createdAt,
        viaCli = false,
    )

    fun reinvite(
        tenantId: UUID,
        createdAt: Instant = NOW,
        viaCli: Boolean = false,
    ) = TenantRequest.reinvite(UUID.randomUUID(), "alice", tenantId, CONTACT, cipher, createdAt, viaCli)

    fun change(tenantId: UUID) =
        TenantRequest.entitlementChange(
            UUID.randomUUID(),
            "alice",
            tenantId,
            Entitlements(Plan.FREE, setOf(Feature.GROUPS), mapOf(Limit.MAX_USERS to 10)),
            Entitlements(Plan.HUB, overrides = mapOf(Limit.MAX_USERS to 500)),
            NOW,
            viaCli = false,
        )

    fun add(request: TenantRequest) = ops.execute { requests.add(it, request) }

    fun find(id: UUID): TenantRequest = ops.execute { requests.find(it, id) }.shouldNotBeNull()

    fun decide(request: TenantRequest) = ops.execute { requests.saveDecision(it, request) }

    /** A re-invite approved once, so it waits for [DELAY]. Returns it as stored, at its new version. */
    fun scheduled(
        tenantId: UUID = tenant(),
        createdAt: Instant = NOW,
    ): TenantRequest {
        val request = reinvite(tenantId, createdAt).also(::add)
        val loaded = find(request.id).apply { approve("bob", required = 1, NOW, DELAY, counts = ALL) }
        ops.execute { requests.addApproval(it, loaded) }
        return find(request.id)
    }
}

class TenantRequestsTest :
    FunSpec({
        context("round trip") {
            test("a creation comes back without its ciphertext") {
                Requests().run {
                    val request = creation()
                    add(request)

                    val found = find(request.id)

                    found.author shouldBe "alice"
                    found.viaCli shouldBe false
                    found.status shouldBe RequestStatus.PENDING
                    found.tenantId.shouldBeNull()
                    found.createdAt shouldBe NOW
                    found.version shouldBe 0
                    found.approvals.shouldBeEmpty()
                    val payload = found.payload.shouldBeInstanceOf<Creation>()
                    payload.companyName shouldBe "Acme"
                    payload.customerRef shouldBe "CRM-42"
                    payload.subdomain.value shouldBe "acme"
                    payload.target shouldBe TARGET
                    payload.contact.domain shouldBe "acme.example"
                    payload.contact.ciphertext.shouldBeNull()
                }
            }

            test("a request of the CLI comes back marked so") {
                Requests().run {
                    val request = reinvite(tenant(), viaCli = true)
                    add(request)

                    find(request.id).viaCli shouldBe true
                }
            }

            test("an entitlement change keeps both states") {
                Requests().run {
                    val request = change(tenant())
                    add(request)

                    val found = find(request.id)

                    found.kind shouldBe RequestKind.ENTITLEMENTS
                    found.tenantId shouldBe request.tenantId
                    found.payload shouldBe request.payload
                    found.payload
                        .shouldBeInstanceOf<EntitlementChange>()
                        .from.grants shouldBe setOf(Feature.GROUPS)
                }
            }

            test("a re-invite keeps its tenant and the domain of its contact") {
                Requests().run {
                    val request = reinvite(tenant())
                    add(request)

                    val found = find(request.id)

                    found.kind shouldBe RequestKind.REINVITE
                    found.tenantId shouldBe request.tenantId
                    found.payload
                        .shouldBeInstanceOf<Reinvite>()
                        .contact.domain shouldBe "acme.example"
                }
            }

            test("an unknown request is not found") {
                Requests().run {
                    ops.execute { requests.find(it, UUID.randomUUID()) }.shouldBeNull()
                }
            }
        }

        context("pending duplicates") {
            test("a second pending creation of one subdomain is refused") {
                Requests().run {
                    add(creation("acme"))

                    shouldThrow<SubdomainTaken> { add(creation("acme")) }
                }
            }

            test("a decided creation leaves its subdomain to the next request") {
                Requests().run {
                    val first = creation("acme").also(::add)
                    decide(find(first.id).apply { cancel("alice", NOW, viaCli = false) })

                    add(creation("acme"))

                    ops.execute { requests.list(it, RequestStatus.PENDING) } shouldHaveSize 1
                }
            }

            test("a second pending entitlement change of one tenant is refused as a conflict") {
                Requests().run {
                    val tenant = tenant()
                    add(change(tenant))

                    shouldThrow<PendingRequestExists> { add(change(tenant)) }
                }
            }

            test("two re-invites of one tenant may wait at once") {
                Requests().run {
                    val tenant = tenant()
                    add(reinvite(tenant))
                    add(reinvite(tenant))

                    ops.execute { requests.list(it, RequestStatus.PENDING) } shouldHaveSize 2
                }
            }
        }

        context("list") {
            test("lists at most 100 of a status, newest first") {
                Requests().run {
                    val tenant = tenant()
                    val added = (0L..100L).map { reinvite(tenant, NOW.plusSeconds(it)).also(::add) }
                    val other = creation(createdAt = NOW.minusSeconds(1)).also(::add)
                    decide(find(other.id).apply { reject("bob", "duplicate", NOW) })

                    val pending = ops.execute { requests.list(it, RequestStatus.PENDING) }

                    pending shouldHaveSize 100
                    pending.map { it.id } shouldContainExactly added.reversed().take(100).map { it.id }
                    ops.execute { requests.list(it, RequestStatus.REJECTED) }.map { it.id } shouldContainExactly listOf(other.id)
                    ops.execute { requests.list(it, null) }.first().id shouldBe added.last().id
                }
            }

            test("a scheduled request is never cut off by the cap") {
                Requests().run {
                    val tenant = tenant()
                    val oldest = scheduled(tenant, NOW.minusSeconds(10))
                    val added = (0L..100L).map { reinvite(tenant, NOW.plusSeconds(it)).also(::add) }

                    val all = ops.execute { requests.list(it, null) }

                    all shouldHaveSize 101
                    all.last().id shouldBe oldest.id
                    all.first().id shouldBe added.last().id
                    ops.execute { requests.list(it, RequestStatus.SCHEDULED) }.map { it.id } shouldContainExactly listOf(oldest.id)
                }
            }
        }

        context("decisions") {
            test("an approval moves the version and comes back with the request") {
                Requests().run {
                    val request = creation().also(::add)
                    val loaded = find(request.id)
                    loaded.approve("Bob", required = 2, NOW, Duration.ZERO, counts = ALL)

                    ops.execute { requests.addApproval(it, loaded) } shouldBe 1

                    val found = find(request.id)
                    found.version shouldBe 1
                    found.status shouldBe RequestStatus.PENDING
                    found.approvals shouldContainExactly listOf(Approval("bob", NOW))
                }
            }

            test("an approval of a stale version is refused and not stored") {
                Requests().run {
                    val request = creation().also(::add)
                    val first = find(request.id).apply { approve("bob", required = 2, NOW, Duration.ZERO, counts = ALL) }
                    val second = find(request.id).apply { approve("carol", required = 2, NOW, Duration.ZERO, counts = ALL) }
                    ops.execute { requests.addApproval(it, first) }

                    shouldThrow<VersionConflictException> {
                        ops.execute { requests.addApproval(it, second) }
                    }

                    find(request.id).approvals.map { it.operator } shouldContainExactly listOf("bob")
                }
            }

            test("the last approval stores the decision and the new tenant") {
                Requests().run {
                    val request = creation().also(::add)
                    val loaded = find(request.id).apply { approve("bob", required = 1, NOW, Duration.ZERO, counts = ALL) }
                    val tenant = tenant()

                    ops.execute { dsl ->
                        val version = requests.addApproval(dsl, loaded)
                        loaded.linkTenant(tenant)
                        requests.saveDecision(dsl, loaded, version)
                    }

                    val found = find(request.id)
                    found.status shouldBe RequestStatus.APPROVED
                    found.decidedBy shouldBe "bob"
                    found.decidedAt shouldBe NOW
                    found.tenantId shouldBe tenant
                    found.version shouldBe 2
                }
            }

            test("a rejection keeps its reason") {
                Requests().run {
                    val request = reinvite(tenant()).also(::add)

                    decide(find(request.id).apply { reject("bob", "wrong person", NOW) })

                    val found = find(request.id)
                    found.status shouldBe RequestStatus.REJECTED
                    found.reason shouldBe "wrong person"
                    found.decidedBy shouldBe "bob"
                }
            }

            test("a decision of a stale version is refused") {
                Requests().run {
                    val request = reinvite(tenant()).also(::add)
                    val stale = find(request.id)
                    decide(find(request.id).apply { cancel("alice", NOW, viaCli = false) })

                    shouldThrow<VersionConflictException> { decide(stale.apply { reject("bob", "no", NOW) }) }

                    find(request.id).status shouldBe RequestStatus.CANCELLED
                }
            }
        }

        context("schedule, apply and veto") {
            test("the last approval of a re-invite stores its time, and worker reads it back") {
                Requests().run {
                    val found = scheduled()

                    found.status shouldBe RequestStatus.SCHEDULED
                    found.effectiveAt shouldBe NOW.plus(DELAY)
                    found.decidedBy shouldBe "bob"
                    found.version shouldBe 1
                    worker.execute { requests.find(it, found.id) }.shouldNotBeNull().effectiveAt shouldBe NOW.plus(DELAY)
                }
            }

            test("worker stores the outcome at the version it read, and moves it") {
                Requests().run {
                    val applied = scheduled()
                    val failed = scheduled()

                    worker.execute { dsl -> requests.saveOutcome(dsl, requests.lock(dsl, applied.id)!!.apply { applied() }) } shouldBe 2
                    worker.execute { dsl -> requests.saveOutcome(dsl, requests.lock(dsl, failed.id)!!.apply { fail("gone") }) }

                    find(applied.id).run {
                        status shouldBe RequestStatus.APPROVED
                        decidedBy shouldBe "bob"
                        failure.shouldBeNull()
                    }
                    find(failed.id).run {
                        status shouldBe RequestStatus.FAILED
                        failure shouldBe "gone"
                        version shouldBe 2
                    }
                    shouldThrow<VersionConflictException> { worker.execute { requests.saveOutcome(it, applied.apply { fail("late") }) } }
                }
            }

            test("a veto keeps its reason, who and when, and leaves the decision as it was") {
                Requests().run {
                    val request = scheduled()
                    val later = NOW.plusSeconds(60)

                    ops.execute { dsl -> requests.saveVeto(dsl, requests.lock(dsl, request.id)!!.apply { veto("carol", "no", later) }) }

                    find(request.id).run {
                        status shouldBe RequestStatus.VETOED
                        vetoedBy shouldBe "carol"
                        vetoedAt shouldBe later
                        vetoReason shouldBe "no"
                        decidedBy shouldBe "bob"
                        decidedAt shouldBe NOW
                        version shouldBe 2
                    }
                    shouldThrow<VersionConflictException> {
                        ops.execute { requests.saveVeto(it, request.apply { veto("dave", "late", later) }) }
                    }
                }
            }

            test("an unknown request locks nothing") {
                Requests().run {
                    worker.execute { requests.lock(it, UUID.randomUUID()) }.shouldBeNull()
                }
            }
        }

        context("the contact") {
            test("worker reads the contact of a request and of a tenant's creation") {
                Requests().run {
                    val reinvite = reinvite(tenant()).also(::add)
                    val creation = creation().also(::add)
                    val tenant = tenant()
                    val loaded = find(creation.id).apply { approve("bob", required = 1, NOW, Duration.ZERO, counts = ALL) }
                    ops.execute { dsl ->
                        val version = requests.addApproval(dsl, loaded)
                        requests.saveDecision(dsl, loaded.apply { linkTenant(tenant) }, version)
                    }

                    val ofReinvite = worker.execute { requests.findContact(it, reinvite.id) }.shouldNotBeNull()
                    ofReinvite.kind shouldBe RequestKind.REINVITE
                    ofReinvite.tenantId shouldBe reinvite.tenantId
                    ofReinvite.status shouldBe RequestStatus.PENDING
                    ofReinvite.contact(cipher) shouldBe CONTACT
                    val ofTenant = worker.execute { requests.findCreationContact(it, tenant) }.shouldNotBeNull()
                    ofTenant.requestId shouldBe creation.id
                    ofTenant.contact(cipher) shouldBe CONTACT
                }
            }

            test("a pending creation gives its tenant no contact yet") {
                Requests().run {
                    add(creation())

                    worker.execute { requests.findCreationContact(it, tenant()) }.shouldBeNull()
                    worker.execute { requests.findContact(it, UUID.randomUUID()) }.shouldBeNull()
                }
            }

            test("erasing the contact leaves the request as history") {
                Requests().run {
                    val request = reinvite(tenant()).also(::add)

                    worker.execute { requests.eraseContact(it, request.id) }
                    worker.execute { requests.eraseContact(it, request.id) }

                    worker
                        .execute { requests.findContact(it, request.id) }
                        .shouldNotBeNull()
                        .contact(cipher)
                        .shouldBeNull()
                    val found = find(request.id)
                    found.version shouldBe 0
                    found.status shouldBe RequestStatus.PENDING
                    found.payload
                        .shouldBeInstanceOf<Reinvite>()
                        .contact.domain
                        .shouldBeNull()
                }
            }

            test("ops cannot read the contact, and worker reads the request it applies") {
                Requests().run {
                    val request = reinvite(tenant()).also(::add)

                    shouldThrow<DataAccessException> {
                        ops.execute { requests.findContact(it, request.id) }
                    }.message shouldContain "permission denied"
                    worker.execute { requests.find(it, request.id) }.shouldNotBeNull().author shouldBe "alice"
                }
            }
        }
    })
