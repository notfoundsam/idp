package idp.tenancy.domain

import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.testing.TestOpenBao
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val ALL: (Approval) -> Boolean = { true }

private const val CONTACT = "first.admin@acme.example"
private val NOW: Instant = Instant.parse("2026-12-22T10:00:00Z")
private val LATER: Instant = NOW.plusSeconds(60)
private val DELAY: Duration = Duration.ofHours(24)
private val FREE = Entitlements(Plan.FREE)

private val cipher: FieldCipher by lazy {
    val root = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    FieldCipher.platform(root, root.createKey("requests-${UUID.randomUUID()}"))
}

private fun creation(
    companyName: String = "Acme",
    customerRef: String? = null,
    target: Entitlements = FREE,
    contact: String = CONTACT,
    author: String = "Alice",
) = TenantRequest.creation(
    UUID.randomUUID(),
    author,
    companyName,
    customerRef,
    Subdomain.generated(SecureRandom()),
    contact,
    target,
    cipher,
    NOW,
    viaCli = false,
)

/** Every state test starts from one, so it needs no key. */
private fun pending(
    author: String = "Alice",
    viaCli: Boolean = false,
) = TenantRequest.entitlementChange(UUID.randomUUID(), author, UUID.randomUUID(), FREE, Entitlements(Plan.HUB), NOW, viaCli)

private fun reinvite(author: String = "Alice") =
    TenantRequest.reinvite(UUID.randomUUID(), author, UUID.randomUUID(), CONTACT, cipher, NOW, viaCli = false)

private fun scheduled(): TenantRequest = reinvite().apply { approve("bob", required = 1, NOW, DELAY, counts = ALL) }

private const val FIRST_RUN = "arn:aws:sts::123456789012:assumed-role/idp-cli/0123456789abcdef"
private const val LATER_RUN = "arn:aws:sts::123456789012:assumed-role/idp-cli/fedcba9876543210"

private fun decided(status: RequestStatus): TenantRequest =
    pending().apply {
        when (status) {
            RequestStatus.PENDING -> Unit
            RequestStatus.APPROVED -> approve("bob", required = 1, NOW, DELAY, counts = ALL)
            RequestStatus.REJECTED -> reject("bob", "not a customer", NOW)
            RequestStatus.CANCELLED -> cancel("Alice", NOW, viaCli = false)
            else -> error("An entitlement change is never $status")
        }
    }

class TenantRequestTest :
    FunSpec({
        context("submit") {
            test("a creation keeps its fields trimmed and seals the contact") {
                val request = creation(companyName = "  Acme Corp ", customerRef = " CRM-42 ")

                request.status shouldBe RequestStatus.PENDING
                request.kind shouldBe RequestKind.CREATE
                request.tenantId.shouldBeNull()
                request.approvals.shouldBeEmpty()
                request.createdAt shouldBe NOW
                request.version shouldBe 0
                val payload = request.payload.shouldBeInstanceOf<Creation>()
                payload.companyName shouldBe "Acme Corp"
                payload.customerRef shouldBe "CRM-42"
                payload.contact.domain shouldBe "acme.example"
                payload.contact.toString() shouldBe "***@acme.example"
                payload.contact.mask shouldBe "***@acme.example"
                RequestContact(request.id, request.kind, null, request.status, payload.contact.ciphertext).contact(cipher) shouldBe CONTACT
            }

            test("a blank customer reference is none") {
                creation(customerRef = "  ")
                    .payload
                    .shouldBeInstanceOf<Creation>()
                    .customerRef
                    .shouldBeNull()
            }

            test("a company name and a customer reference may reach their limits") {
                val payload = creation(companyName = "a".repeat(200), customerRef = "r".repeat(100)).payload as Creation

                payload.companyName.length shouldBe 200
                payload.customerRef?.length shouldBe 100
            }

            listOf("", "   ", "a".repeat(201)).forEach { name ->
                test("a company name of ${name.length} characters is refused") {
                    shouldThrow<InvalidRequest> { creation(companyName = name) }
                }
            }

            test("a customer reference over 100 characters is refused") {
                shouldThrow<InvalidRequest> { creation(customerRef = "r".repeat(101)) }
            }

            test("a contact that is not an email address is refused") {
                shouldThrow<InvalidRequest> { creation(contact = "admin") }
            }

            test("a contact may reach 254 characters, and one more is refused") {
                val domain = "@acme.example"

                (creation(contact = "a".repeat(254 - domain.length) + domain).payload as Creation).contact.domain shouldBe "acme.example"
                shouldThrow<InvalidRequest> { creation(contact = "a".repeat(255 - domain.length) + domain) }
            }

            test("a request needs an author") {
                shouldThrow<InvalidRequest> { creation(author = " ") }
            }

            test("a grant the target plan already has is refused") {
                shouldThrow<InvalidRequest> { creation(target = Entitlements(Plan.HUB, grants = setOf(Feature.GROUPS))) }
                shouldThrow<InvalidRequest> {
                    TenantRequest.entitlementChange(
                        UUID.randomUUID(),
                        "alice",
                        UUID.randomUUID(),
                        FREE,
                        Entitlements(Plan.HUB, grants = setOf(Feature.GROUPS)),
                        NOW,
                        viaCli = false,
                    )
                }
            }

            test("a negative limit is refused, of a creation and of an entitlement change") {
                val negative = Entitlements(Plan.FREE, overrides = mapOf(Limit.MAX_USERS to -1))

                shouldThrow<InvalidRequest> { creation(target = negative) }
                shouldThrow<InvalidRequest> {
                    TenantRequest.entitlementChange(
                        UUID.randomUUID(),
                        "alice",
                        UUID.randomUUID(),
                        Entitlements(Plan.HUB),
                        negative,
                        NOW,
                        viaCli = false,
                    )
                }
            }

            test("a limit of 0 is taken, by a creation and by an entitlement change") {
                val zero = Entitlements(Plan.FREE, overrides = mapOf(Limit.MAX_USERS to 0))

                (creation(target = zero).payload as Creation).target shouldBe zero
                TenantRequest
                    .entitlementChange(
                        UUID.randomUUID(),
                        "alice",
                        UUID.randomUUID(),
                        FREE,
                        zero,
                        NOW,
                        viaCli = false,
                    ).payload shouldBe
                    EntitlementChange(FREE, zero)
            }

            test("an entitlement change keeps both states") {
                val tenant = UUID.randomUUID()
                val to = Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN), mapOf(Limit.MAX_USERS to 5))

                val request = TenantRequest.entitlementChange(UUID.randomUUID(), "alice", tenant, FREE, to, NOW, viaCli = false)

                request.kind shouldBe RequestKind.ENTITLEMENTS
                request.tenantId shouldBe tenant
                request.payload shouldBe EntitlementChange(FREE, to)
            }

            test("an entitlement change to the current state is refused") {
                shouldThrow<InvalidRequest> {
                    TenantRequest.entitlementChange(UUID.randomUUID(), "alice", UUID.randomUUID(), FREE, FREE, NOW, viaCli = false)
                }
            }

            test("a re-invite seals its contact") {
                val request = TenantRequest.reinvite(UUID.randomUUID(), "alice", UUID.randomUUID(), CONTACT, cipher, NOW, viaCli = false)

                request.kind shouldBe RequestKind.REINVITE
                val contact = request.payload.shouldBeInstanceOf<Reinvite>().contact
                contact.domain shouldBe "acme.example"
                RequestContact(request.id, request.kind, request.tenantId, request.status, contact.ciphertext).contact(cipher) shouldBe
                    CONTACT
            }

            test("a re-invite to an address that is not an email is refused") {
                shouldThrow<InvalidRequest> {
                    TenantRequest.reinvite(UUID.randomUUID(), "alice", UUID.randomUUID(), "nobody", cipher, NOW, viaCli = false)
                }
            }

            test("no class that holds a contact prints it") {
                val created = creation()
                val reinvite = TenantRequest.reinvite(UUID.randomUUID(), "alice", UUID.randomUUID(), CONTACT, cipher, NOW, viaCli = false)

                listOf(created, created.payload, (created.payload as Creation).contact, reinvite, reinvite.payload).forEach {
                    it.toString() shouldNotContain "first.admin"
                }
            }

            test("an erased contact reads as none") {
                SealedContact(null, null).toString() shouldBe "erased"
                SealedContact(null, null).mask.shouldBeNull()
                RequestContact(UUID.randomUUID(), RequestKind.REINVITE, UUID.randomUUID(), RequestStatus.APPROVED, null)
                    .contact(cipher)
                    .shouldBeNull()
            }
        }

        context("approve") {
            test("the only approval needed applies the request") {
                val request = pending()

                request.approve("bob", required = 1, NOW, DELAY, counts = ALL) shouldBe ApprovalOutcome.ADDED_AND_DECIDES

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "bob"
                request.decidedAt shouldBe NOW
                request.approvals shouldContainExactly listOf(Approval("bob", NOW))
            }

            test("three approvals are needed when three are required") {
                val request = pending()

                request.approve("bob", required = 3, NOW, DELAY, counts = ALL) shouldBe ApprovalOutcome.ADDED
                request.approve("carol", required = 3, NOW, DELAY, counts = ALL) shouldBe ApprovalOutcome.ADDED
                request.status shouldBe RequestStatus.PENDING
                request.decidedBy.shouldBeNull()
                request.approve("dave", required = 3, LATER, DELAY, counts = ALL) shouldBe ApprovalOutcome.ADDED_AND_DECIDES

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "dave"
                request.decidedAt shouldBe LATER
                request.approvals.map { it.operator } shouldContainExactly listOf("bob", "carol", "dave")
            }

            test("a threshold lowered meanwhile applies the request at the next approval") {
                val request = pending()
                request.approve("bob", required = 3, NOW, DELAY, counts = ALL)

                request.approve("carol", required = 1, NOW, DELAY, counts = ALL) shouldBe ApprovalOutcome.ADDED_AND_DECIDES
            }

            listOf("Alice", "alice", "ALICE").forEach { name ->
                test("the author cannot approve as '$name'") {
                    val request = pending(author = "Alice")

                    shouldThrow<ForbiddenRequestChange> { request.approve(name, required = 1, NOW, DELAY, counts = ALL) }

                    request.approvals.shouldBeEmpty()
                }
            }

            test("an operator approves once, whatever the case of the name") {
                val request = pending()
                request.approve("Bob", required = 2, NOW, DELAY, counts = ALL)

                shouldThrow<ForbiddenRequestChange> { request.approve("bob", required = 2, NOW, DELAY, counts = ALL) }

                request.approvals shouldContainExactly listOf(Approval("bob", NOW))
                request.status shouldBe RequestStatus.PENDING
            }

            test("a repeated approval applies a request that a lowered threshold finds with enough approvals, and adds none") {
                val request = pending()
                request.approve("bob", required = 2, NOW, DELAY, counts = ALL)

                request.approve("Bob", required = 1, LATER, DELAY, counts = ALL) shouldBe ApprovalOutcome.REPEAT_DECIDES

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "Bob"
                request.decidedAt shouldBe LATER
                request.approvals shouldContainExactly listOf(Approval("bob", NOW))
            }

            test("only approvals that still count apply it, so one of an operator who left is void") {
                val request = pending()
                request.approve("bob", required = 2, NOW, DELAY, counts = ALL)
                request.approve("carol", required = 3, NOW, DELAY, counts = ALL)
                val bobLeft: (Approval) -> Boolean = { it.operator != "bob" }

                request.approve("Dave", required = 3, LATER, DELAY, bobLeft) shouldBe ApprovalOutcome.ADDED
                request.counted(bobLeft) shouldBe 2
                request.approve("erin", required = 3, LATER, DELAY, bobLeft) shouldBe ApprovalOutcome.ADDED_AND_DECIDES
            }

            test("a repeated approval is refused while void ones leave the request short") {
                val request = pending()
                request.approve("bob", required = 2, NOW, DELAY, counts = ALL)
                request.approve("carol", required = 3, NOW, DELAY, counts = ALL)

                shouldThrow<ForbiddenRequestChange> { request.approve("carol", required = 2, LATER, DELAY) { it.operator != "bob" } }

                request.status shouldBe RequestStatus.PENDING
            }

            test("an operator whose approval went void approves again, and the new approval takes the place of the old one") {
                val request = pending()
                request.approve("bob", required = 3, NOW, DELAY, counts = ALL)
                request.approve("carol", required = 3, NOW, DELAY, counts = ALL)
                val voidBefore: (Approval) -> Boolean = { it.approvedAt.isAfter(NOW) }

                request.approve("Bob", required = 2, LATER, DELAY, voidBefore) shouldBe ApprovalOutcome.ADDED

                request.approvals shouldContainExactly listOf(Approval("carol", NOW), Approval("bob", LATER))
                request.counted(voidBefore) shouldBe 1
                request.status shouldBe RequestStatus.PENDING
                shouldThrow<ForbiddenRequestChange> { request.approve("bob", required = 2, LATER, DELAY, voidBefore) }
            }

            listOf(0, -1).forEach { required ->
                test("$required required approvals are refused") {
                    shouldThrow<IllegalArgumentException> { pending().approve("bob", required, NOW, DELAY, counts = ALL) }
                }
            }
        }

        context("schedule") {
            test("the last approval of a re-invite schedules it for the delay later, with its approver as the one who decided it") {
                val request = reinvite()

                request.approve("bob", required = 1, NOW, DELAY, counts = ALL) shouldBe ApprovalOutcome.ADDED_AND_DECIDES

                request.status shouldBe RequestStatus.SCHEDULED
                request.effectiveAt shouldBe NOW.plus(DELAY)
                request.decidedBy shouldBe "bob"
                request.decidedAt shouldBe NOW
            }

            test("an approval short of the number leaves a re-invite pending, without a time") {
                val request = reinvite()

                request.approve("bob", required = 2, NOW, DELAY, counts = ALL) shouldBe ApprovalOutcome.ADDED

                request.status shouldBe RequestStatus.PENDING
                request.effectiveAt.shouldBeNull()
            }

            test("a creation and an entitlement change still apply at once") {
                creation().apply { approve("bob", required = 1, NOW, DELAY, counts = ALL) }.run {
                    status shouldBe RequestStatus.APPROVED
                    effectiveAt.shouldBeNull()
                }
                pending().apply { approve("bob", required = 1, NOW, DELAY, counts = ALL) }.status shouldBe RequestStatus.APPROVED
            }

            test("a scheduled re-invite is not due before its time, and is from then on") {
                val request = scheduled()

                shouldThrow<RequestNotDue> { request.ensureDue(NOW.plus(DELAY).minusMillis(1)) }
                request.ensureDue(NOW.plus(DELAY))
            }

            test("applied, it keeps who decided it and when") {
                val request = scheduled()

                request.applied()

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "bob"
                request.decidedAt shouldBe NOW
                shouldThrow<ForbiddenRequestChange> { request.applied() }
                shouldThrow<ForbiddenRequestChange> { request.ensureDue(LATER.plus(DELAY)) }
            }

            test("failed, it says why") {
                val request = scheduled()

                request.fail("the tenant is suspended")

                request.status shouldBe RequestStatus.FAILED
                request.failure shouldBe "the tenant is suspended"
                shouldThrow<ForbiddenRequestChange> { request.fail("again") }
            }

            test("a pending request neither applies nor fails as a scheduled one") {
                shouldThrow<ForbiddenRequestChange> { reinvite().applied() }
                shouldThrow<ForbiddenRequestChange> { reinvite().fail("no") }
                shouldThrow<ForbiddenRequestChange> { reinvite().ensureDue(NOW) }
            }

            test("a scheduled request takes no approval, rejection or cancellation") {
                val request = scheduled()

                shouldThrow<ForbiddenRequestChange> { request.approve("carol", required = 1, LATER, DELAY, counts = ALL) }
                shouldThrow<ForbiddenRequestChange> { request.reject("carol", "late", LATER) }
                shouldThrow<ForbiddenRequestChange> { request.cancel("Alice", LATER, viaCli = false) }

                request.status shouldBe RequestStatus.SCHEDULED
            }
        }

        context("veto") {
            test("any operator vetoes a scheduled request with a trimmed reason, its author and approver included") {
                listOf("carol", "Alice", "bob").forEach { operator ->
                    val request = scheduled()

                    request.veto(operator, "  wrong address ", LATER)

                    request.status shouldBe RequestStatus.VETOED
                    request.vetoedBy shouldBe operator
                    request.vetoedAt shouldBe LATER
                    request.vetoReason shouldBe "wrong address"
                    request.decidedBy shouldBe "bob"
                    request.decidedAt shouldBe NOW
                    request.reason.shouldBeNull()
                }
            }

            test("a veto past the time is taken while the request is still scheduled") {
                val request = scheduled()

                request.veto("carol", "stuck", NOW.plus(DELAY).plus(DELAY))

                request.status shouldBe RequestStatus.VETOED
            }

            test("a reason may reach 500 characters") {
                scheduled().apply { veto("carol", "r".repeat(500), LATER) }.vetoReason?.length shouldBe 500
            }

            listOf("", "  ", "r".repeat(501)).forEach { reason ->
                test("a veto with a reason of ${reason.length} characters is refused") {
                    val request = scheduled()

                    shouldThrow<InvalidRequest> { request.veto("carol", reason, LATER) }

                    request.status shouldBe RequestStatus.SCHEDULED
                }
            }

            test("only a scheduled request is vetoed, and a veto is final") {
                val pending = reinvite()
                val applied = scheduled().apply { applied() }
                val failed = scheduled().apply { fail("no") }
                val vetoed = scheduled().apply { veto("carol", "no", LATER) }
                val decided = listOf(RequestStatus.APPROVED, RequestStatus.REJECTED, RequestStatus.CANCELLED).map(::decided)

                (listOf(pending, applied, failed, vetoed) + decided).forEach { request ->
                    val status = request.status
                    shouldThrow<RequestNotScheduled> { request.veto("dave", "late", LATER) }
                    request.status shouldBe status
                }
                shouldThrow<ForbiddenRequestChange> { vetoed.approve("dave", required = 1, LATER, DELAY, counts = ALL) }
            }
        }

        context("reject") {
            test("another operator rejects with a trimmed reason") {
                val request = pending()

                request.reject("bob", "  not a customer ", NOW)

                request.status shouldBe RequestStatus.REJECTED
                request.decidedBy shouldBe "bob"
                request.decidedAt shouldBe NOW
                request.reason shouldBe "not a customer"
            }

            test("a reason may reach 500 characters") {
                pending().apply { reject("bob", "r".repeat(500), NOW) }.reason?.length shouldBe 500
            }

            listOf("", "  ", "r".repeat(501)).forEach { reason ->
                test("a reason of ${reason.length} characters is refused") {
                    val request = pending()

                    shouldThrow<InvalidRequest> { request.reject("bob", reason, NOW) }

                    request.status shouldBe RequestStatus.PENDING
                }
            }

            test("the author cannot reject") {
                shouldThrow<ForbiddenRequestChange> { pending(author = "Alice").reject("alice", "changed my mind", NOW) }
            }

            test("an operator who approved may still reject") {
                val request = pending()
                request.approve("bob", required = 2, NOW, DELAY, counts = ALL)

                request.reject("bob", "the contract fell through", LATER)

                request.status shouldBe RequestStatus.REJECTED
                request.decidedBy shouldBe "bob"
            }
        }

        context("cancel") {
            test("the author cancels, whatever the case of the name") {
                val request = pending(author = "Alice")

                request.cancel("alice", NOW, viaCli = false)

                request.status shouldBe RequestStatus.CANCELLED
                request.decidedBy shouldBe "alice"
                request.decidedAt shouldBe NOW
            }

            test("nobody else cancels") {
                val request = pending(author = "Alice")

                shouldThrow<ForbiddenRequestChange> { request.cancel("bob", NOW, viaCli = false) }

                request.status shouldBe RequestStatus.PENDING
            }

            test("any run of the CLI cancels what another run of the CLI submitted, and the request names each run") {
                val request = pending(author = FIRST_RUN, viaCli = true)

                request.cancel(LATER_RUN, NOW, viaCli = true)

                request.status shouldBe RequestStatus.CANCELLED
                request.author shouldBe FIRST_RUN
                request.decidedBy shouldBe LATER_RUN
            }

            test("the CLI cancels no request submitted outside it, and nobody outside it cancels one of the CLI") {
                val ofApi = pending(author = "Alice")
                val ofCli = pending(author = FIRST_RUN, viaCli = true)

                shouldThrow<ForbiddenRequestChange> { ofApi.cancel(LATER_RUN, NOW, viaCli = true) }
                shouldThrow<ForbiddenRequestChange> { ofCli.cancel(LATER_RUN, NOW, viaCli = false) }
                shouldThrow<ForbiddenRequestChange> { ofCli.cancel("bob", NOW, viaCli = false) }

                ofApi.status shouldBe RequestStatus.PENDING
                ofCli.status shouldBe RequestStatus.PENDING
            }
        }

        context("a decided request") {
            listOf(RequestStatus.APPROVED, RequestStatus.REJECTED, RequestStatus.CANCELLED).forEach { status ->
                test("a request $status takes no approval, rejection or cancellation") {
                    val request = decided(status)

                    shouldThrow<ForbiddenRequestChange> { request.approve("carol", required = 1, LATER, DELAY, counts = ALL) }
                    shouldThrow<ForbiddenRequestChange> { request.reject("carol", "late", LATER) }
                    shouldThrow<ForbiddenRequestChange> { request.cancel("Alice", LATER, viaCli = false) }

                    request.status shouldBe status
                    request.decidedAt shouldBe NOW
                }
            }
        }

        context("link the tenant") {
            test("an approved creation links its new tenant once") {
                val request = creation().apply { approve("bob", required = 1, NOW, DELAY, counts = ALL) }
                val tenant = UUID.randomUUID()

                request.linkTenant(tenant)

                request.tenantId shouldBe tenant
                shouldThrow<ForbiddenRequestChange> { request.linkTenant(UUID.randomUUID()) }
            }

            test("a pending creation links no tenant") {
                shouldThrow<ForbiddenRequestChange> { creation().linkTenant(UUID.randomUUID()) }
            }

            test("a request of another kind links no tenant") {
                shouldThrow<ForbiddenRequestChange> { decided(RequestStatus.APPROVED).linkTenant(UUID.randomUUID()) }
            }
        }
    })
