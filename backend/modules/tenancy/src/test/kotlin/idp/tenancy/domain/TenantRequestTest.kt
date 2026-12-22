package idp.tenancy.domain

import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantStatus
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
import java.time.Instant
import java.util.UUID

private const val CONTACT = "first.admin@acme.example"
private val NOW: Instant = Instant.parse("2026-12-22T10:00:00Z")
private val LATER: Instant = NOW.plusSeconds(60)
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

private const val FIRST_RUN = "arn:aws:sts::123456789012:assumed-role/idp-cli/0123456789abcdef"
private const val LATER_RUN = "arn:aws:sts::123456789012:assumed-role/idp-cli/fedcba9876543210"

private fun decided(status: RequestStatus): TenantRequest =
    pending().apply {
        when (status) {
            RequestStatus.PENDING -> Unit
            RequestStatus.APPROVED -> approve("bob", required = 1, NOW)
            RequestStatus.REJECTED -> reject("bob", "not a customer", NOW)
            RequestStatus.CANCELLED -> cancel("Alice", NOW, viaCli = false)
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

                request.approve("bob", required = 1, NOW) shouldBe ApprovalOutcome.ADDED_AND_APPLIES

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "bob"
                request.decidedAt shouldBe NOW
                request.approvals shouldContainExactly listOf(Approval("bob", NOW))
            }

            test("three approvals are needed when three are required") {
                val request = pending()

                request.approve("bob", required = 3, NOW) shouldBe ApprovalOutcome.ADDED
                request.approve("carol", required = 3, NOW) shouldBe ApprovalOutcome.ADDED
                request.status shouldBe RequestStatus.PENDING
                request.decidedBy.shouldBeNull()
                request.approve("dave", required = 3, LATER) shouldBe ApprovalOutcome.ADDED_AND_APPLIES

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "dave"
                request.decidedAt shouldBe LATER
                request.approvals.map { it.operator } shouldContainExactly listOf("bob", "carol", "dave")
            }

            test("a threshold lowered meanwhile applies the request at the next approval") {
                val request = pending()
                request.approve("bob", required = 3, NOW)

                request.approve("carol", required = 1, NOW) shouldBe ApprovalOutcome.ADDED_AND_APPLIES
            }

            listOf("Alice", "alice", "ALICE").forEach { name ->
                test("the author cannot approve as '$name'") {
                    val request = pending(author = "Alice")

                    shouldThrow<ForbiddenRequestChange> { request.approve(name, required = 1, NOW) }

                    request.approvals.shouldBeEmpty()
                }
            }

            test("an operator approves once, whatever the case of the name") {
                val request = pending()
                request.approve("Bob", required = 2, NOW)

                shouldThrow<ForbiddenRequestChange> { request.approve("bob", required = 2, NOW) }

                request.approvals shouldContainExactly listOf(Approval("bob", NOW))
                request.status shouldBe RequestStatus.PENDING
            }

            test("a repeated approval applies a request that a lowered threshold finds with enough approvals, and adds none") {
                val request = pending()
                request.approve("bob", required = 2, NOW)

                request.approve("Bob", required = 1, LATER) shouldBe ApprovalOutcome.REPEAT_APPLIES

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "Bob"
                request.decidedAt shouldBe LATER
                request.approvals shouldContainExactly listOf(Approval("bob", NOW))
            }

            listOf(0, -1).forEach { required ->
                test("$required required approvals are refused") {
                    shouldThrow<IllegalArgumentException> { pending().approve("bob", required, NOW) }
                }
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
                request.approve("bob", required = 2, NOW)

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

                    shouldThrow<ForbiddenRequestChange> { request.approve("carol", required = 1, LATER) }
                    shouldThrow<ForbiddenRequestChange> { request.reject("carol", "late", LATER) }
                    shouldThrow<ForbiddenRequestChange> { request.cancel("Alice", LATER, viaCli = false) }

                    request.status shouldBe status
                    request.decidedAt shouldBe NOW
                }
            }
        }

        context("the bootstrap of the service tenant") {
            fun bootstrap() =
                TenantRequest.creation(
                    UUID.randomUUID(),
                    "cli",
                    "Platform",
                    null,
                    Subdomain.serviceTenant(),
                    CONTACT,
                    Entitlements(Plan.HUB),
                    cipher,
                    NOW,
                    viaCli = false,
                )

            test("approves the request of the service tenant without approvals") {
                val request = bootstrap()

                request.approveAsBootstrap("cli", LATER)

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "cli"
                request.decidedAt shouldBe LATER
                request.approvals.shouldBeEmpty()
                request.linkTenant(UUID.randomUUID())
            }

            test("refuses any other request") {
                val customer = creation()
                val change = pending()

                shouldThrow<ForbiddenRequestChange> { customer.approveAsBootstrap("cli", LATER) }
                shouldThrow<ForbiddenRequestChange> { change.approveAsBootstrap("cli", LATER) }

                customer.status shouldBe RequestStatus.PENDING
                change.status shouldBe RequestStatus.PENDING
            }

            test("refuses a decided request") {
                val request = bootstrap().apply { cancel("cli", NOW, viaCli = false) }

                shouldThrow<ForbiddenRequestChange> { request.approveAsBootstrap("cli", LATER) }

                request.status shouldBe RequestStatus.CANCELLED
            }
        }

        context("break-glass") {
            fun tenant(
                service: Boolean,
                id: UUID = UUID.randomUUID(),
            ) = Tenant(id, "Platform", TenantStatus.ACTIVE, 1, null, null, null, service = service)

            fun reinvite(tenant: Tenant) = TenantRequest.reinvite(UUID.randomUUID(), "cli", tenant.id, CONTACT, cipher, NOW, viaCli = false)

            test("approves a re-invite to the service tenant without approvals") {
                val service = tenant(service = true)
                val request = reinvite(service)

                request.approveAsBreakGlass("cli", service, LATER)

                request.status shouldBe RequestStatus.APPROVED
                request.decidedBy shouldBe "cli"
                request.decidedAt shouldBe LATER
                request.approvals.shouldBeEmpty()
            }

            test("refuses a re-invite to a customer tenant") {
                val customer = tenant(service = false)
                val request = reinvite(customer)

                shouldThrow<ForbiddenRequestChange> { request.approveAsBreakGlass("cli", customer, LATER) }

                request.status shouldBe RequestStatus.PENDING
            }

            test("refuses a re-invite to another tenant than the one given, and a request of another kind") {
                val service = tenant(service = true)
                val elsewhere = reinvite(tenant(service = false))
                val change =
                    TenantRequest.entitlementChange(UUID.randomUUID(), "cli", service.id, FREE, Entitlements(Plan.HUB), NOW, viaCli = false)

                shouldThrow<ForbiddenRequestChange> { elsewhere.approveAsBreakGlass("cli", service, LATER) }
                shouldThrow<ForbiddenRequestChange> { change.approveAsBreakGlass("cli", service, LATER) }

                elsewhere.status shouldBe RequestStatus.PENDING
                change.status shouldBe RequestStatus.PENDING
            }

            test("refuses a decided request") {
                val service = tenant(service = true)
                val request = reinvite(service).apply { cancel("cli", NOW, viaCli = false) }

                shouldThrow<ForbiddenRequestChange> { request.approveAsBreakGlass("cli", service, LATER) }

                request.status shouldBe RequestStatus.CANCELLED
            }
        }

        context("link the tenant") {
            test("an approved creation links its new tenant once") {
                val request = creation().apply { approve("bob", required = 1, NOW) }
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
