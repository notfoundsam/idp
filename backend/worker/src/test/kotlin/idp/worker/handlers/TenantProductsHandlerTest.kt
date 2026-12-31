package idp.worker.handlers

import idp.audit.application.OperatorAuditService
import idp.catalog.application.CatalogService
import idp.catalog.application.ProductSettings
import idp.catalog.application.ReleasedAttribute
import idp.catalog.application.SignatureAlgorithm
import idp.catalog.application.SignedPart
import idp.federation.application.EntityIdTaken
import idp.federation.application.FederationEvents
import idp.federation.application.FederationService
import idp.federation.application.ManagedByProduct
import idp.federation.application.NameIdFormat
import idp.federation.application.SamlAttribute
import idp.federation.application.ServiceProviderView
import idp.federation.application.SignIn
import idp.federation.application.SpSettings
import idp.federation.spMetadata
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyService
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

private const val ENTITY_ID = "https://wiki.test/saml"
private const val ACS = "https://wiki.test/acs"
private val WIKI = ProductSettings("Wiki", ACS)
private val ALL: (String, java.time.Instant) -> Boolean = { _, _ -> true }

/** The catalog of `ops`, a tenant that holds products, and the handlers of `worker` over the outbox, each on its database role. */
private class Products {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val contacts = FieldCipher.platform(kms, kms.createKey("contacts-${UUID.randomUUID()}"))
    private val opsPlatform = PlatformTransaction(database.role("ops_runtime"))
    private val worker = database.role("worker_runtime")
    private val workerPlatform = PlatformTransaction(worker)
    val journal = CopyOnWriteArrayList<AuditRecord>()
    private val audit =
        object : AuditLog {
            override fun recordChange(record: AuditRecord) {
                journal += record
            }

            override fun recordDenial(record: AuditRecord) = Unit
        }
    private val author = Actor.Operator(UUID.randomUUID().toString())
    private val approver = Actor.Operator(UUID.randomUUID().toString())

    private fun catalogOn(platform: PlatformTransaction) =
        CatalogService(platform, OperatorAuditService(platform), OutboxPublisher(), 1, Duration.ZERO)

    val catalog = catalogOn(opsPlatform)
    private val workerCatalog = catalogOn(workerPlatform)
    private val tenancy = TenancyService(opsPlatform, OperatorAuditService(opsPlatform), OutboxPublisher(), contacts, "idp.test")
    val workerTenancy = TenancyService(workerPlatform, OperatorAuditService(workerPlatform), OutboxPublisher(), contacts, "idp.test")

    private fun federationOn(role: String): Pair<FederationService, IdentityService> {
        val source = if (role == "worker_runtime") worker else database.role(role)
        val transaction = TenantTransaction(source)
        val keys = KeyHierarchy(kms, transaction, PlatformTransaction(source), Duration.ofMinutes(1))
        val identity = IdentityService(transaction, keys, audit, OutboxPublisher())
        return FederationService(transaction, keys, audit, identity) to identity
    }

    private val app = federationOn("app_runtime")
    val federation = app.first
    private val identity = app.second
    private val workerFederation = federationOn("worker_runtime").first

    private fun handler(event: String) = TenantProductsHandler("test-$event", event, workerTenancy, workerCatalog, workerFederation)

    private val handlers =
        listOf(
            ProductChangedHandler(workerTenancy),
            handler(TenancyEvents.ENTITLEMENTS_CHANGED),
            handler(TenancyEvents.PRODUCTS_CHANGED),
            handler(FederationEvents.SP_REMOVED),
        )
    private val outbox =
        OutboxDispatcher(workerPlatform, IdempotentHandler(TenantTransaction(worker)), handlers, retryDelay = Duration.ofSeconds(1))

    fun tenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        sql.update("UPDATE platform.tenants SET kek_uri = ? WHERE id = ?", context.kekUri, id)
        val source = database.role("app_runtime")
        TenantContext.with(context) {
            KeyHierarchy(kms, TenantTransaction(source), PlatformTransaction(source), Duration.ofMinutes(1)).createTenantKey()
            federation.createIdentity("acme.idp.test")
        }
        return context
    }

    /** The alerts and due events have handlers of their own. */
    fun dispatch(): Int = generateSequence { outbox.dispatch() }.takeWhile { it > 0 }.sum()

    private fun carryOut(id: UUID) {
        catalog.approveChange(id, approver, counts = ALL)
        workerCatalog.applyScheduled(id, 1, ALL)
    }

    fun product(
        settings: ProductSettings = WIKI,
        entityId: String = ENTITY_ID,
    ): UUID {
        carryOut(catalog.submitRegister(entityId, settings, null, author))
        return catalog.products().single { it.entityId == entityId }.id
    }

    fun change(
        product: UUID,
        settings: ProductSettings,
        resume: Boolean = false,
    ) = carryOut(catalog.submitUpdate(product, settings, resume, author))

    fun suspend(product: UUID) = catalog.suspendProduct(product, author)

    fun give(
        tenant: TenantContext,
        vararg products: UUID,
    ) {
        val id =
            tenancy.requestEntitlements(
                tenant.tenantId,
                Entitlements.DEFAULT,
                author,
                RequestChannel.API,
                products = products.toSet(),
            )
        tenancy.approveRequest(id, approver, 1, counts = ALL)
    }

    fun state(tenant: TenantContext): List<String> = tenancy.tenant(tenant.tenantId)!!.products.map { it.state }

    fun sps(tenant: TenantContext): List<ServiceProviderView> = TenantContext.with(tenant) { federation.serviceProviders() }

    fun <T> TenantContext.acting(block: FederationService.() -> T): T = TenantContext.with(this) { federation.block() }

    fun user(tenant: TenantContext): UUID =
        TenantContext.with(tenant) { identity.invite("ada@acme.test", UserRole.USER, Actor.User(UUID.randomUUID())) }

    fun actions() = journal.map { it.action }.filter { it.startsWith("sp.") }
}

private val ADMIN = Actor.User(UUID.randomUUID())

class TenantProductsHandlerTest :
    FunSpec({
        test("a product comes to the tenant with every setting, recorded in its journal") {
            Products().run {
                val all =
                    WIKI.copy(
                        attributes = ReleasedAttribute.entries.toSet(),
                        signedPart = SignedPart.BOTH,
                        signatureAlgorithm = SignatureAlgorithm.RSA_SHA256,
                    )
                val wiki = product(all)
                val tenant = tenant()
                give(tenant, wiki)
                state(tenant) shouldContainExactly listOf("PENDING")

                dispatch()

                state(tenant) shouldContainExactly listOf("READY")
                sps(tenant).single().run {
                    productId shouldBe wiki
                    enabled shouldBe true
                    entityId shouldBe ENTITY_ID
                    name shouldBe "Wiki"
                    acs.single().url shouldBe ACS
                    settings.nameIdFormat shouldBe NameIdFormat.PERSISTENT
                    settings.attributes shouldBe SamlAttribute.entries.toSet()
                    settings.signedPart.name shouldBe "BOTH"
                    settings.signatureAlgorithm.name shouldBe "RSA_SHA256"
                }
                val record = journal.single { it.action == "sp.registered" }
                record.actor shouldBe Actor.System
                record.details shouldBe mapOf("entity_id" to ENTITY_ID, "product_id" to wiki.toString())
            }
        }

        test("the names of the settings match those of federation") {
            ReleasedAttribute.entries.map { it.name } shouldBe SamlAttribute.entries.map { it.name }
            SignedPart.entries.map { it.name } shouldBe
                idp.federation.application.SignedPart.entries
                    .map { it.name }
            SignatureAlgorithm.entries.map { it.name } shouldBe
                idp.federation.application.SignatureAlgorithm.entries
                    .map { it.name }
        }

        test("a product that leaves and returns finds everyone under the name it knew") {
            Products().run {
                val wiki = product()
                val tenant = tenant()
                give(tenant, wiki)
                dispatch()
                val sp = sps(tenant).single().id
                val user = user(tenant)
                val name =
                    tenant.acting {
                        assign(sp, listOf(user), ADMIN)
                        signIn(sp, user).shouldBeInstanceOf<SignIn.Granted>().subject.nameId
                    }

                give(tenant)
                dispatch()
                sps(tenant).single().enabled shouldBe false
                tenant.acting { signIn(sp, user) } shouldBe SignIn.Denied(needsEmail = false)

                give(tenant, wiki)
                dispatch()
                sps(tenant).single().id shouldBe sp
                tenant
                    .acting { signIn(sp, user) }
                    .shouldBeInstanceOf<SignIn.Granted>()
                    .subject.nameId shouldBe name
                actions().filter { "product" in it } shouldContainExactly listOf("sp.product_disabled", "sp.product_changed")
            }
        }

        test("a changed product reaches every tenant that holds it, and a repeated event writes nothing") {
            Products().run {
                val wiki = product()
                val holders = List(2) { tenant().also { tenant -> give(tenant, wiki) } }
                val other = tenant()
                dispatch()

                change(wiki, WIKI.copy(name = "Wiki 2", acsUrl = "https://wiki.test/v2"))
                dispatch()

                holders.forEach { tenant ->
                    sps(tenant).single().run {
                        name shouldBe "Wiki 2"
                        acs.map { it.url } shouldContainExactly listOf("https://wiki.test/v2")
                    }
                }
                sps(other).shouldBeEmpty()
                val before = journal.size
                val versions = holders.map { sps(it).single().version }
                sql.update(
                    "UPDATE platform.outbox SET status = 'PENDING', available_at = now() WHERE event_type = 'catalog.product_changed'",
                )
                dispatch()
                journal.size shouldBe before
                holders.map { sps(it).single().version } shouldBe versions
            }
        }

        test("a suspended product signs nobody in until a change lets it run again") {
            Products().run {
                val wiki = product()
                val tenant = tenant()
                give(tenant, wiki)
                dispatch()
                suspend(wiki)
                dispatch()
                sps(tenant).single().enabled shouldBe false

                change(wiki, WIKI.copy(acsUrl = "https://wiki.test/v2"), resume = true)
                dispatch()

                sps(tenant).single().run {
                    enabled shouldBe true
                    acs.single().url shouldBe "https://wiki.test/v2"
                }
            }
        }

        test("events in the wrong order end in what the catalog says now") {
            Products().run {
                val wiki = product()
                val tenant = tenant()
                give(tenant, wiki)
                give(tenant)
                give(tenant, wiki)
                change(wiki, WIKI.copy(name = "Last"))
                sql.update("UPDATE platform.outbox SET available_at = now() - (random() * interval '1 hour')")

                dispatch()

                sps(tenant).single().run {
                    name shouldBe "Last"
                    enabled shouldBe true
                }
                state(tenant) shouldContainExactly listOf("READY")
            }
        }

        test("two events of one tenant at once leave one service provider") {
            Products().run {
                val products = List(3) { product(WIKI.copy(name = "Product $it"), "https://p$it.test") }
                val tenant = tenant()
                give(tenant, *products.toTypedArray())
                repeat(3) { workerTenancy.announceProduct(products.first()) }

                List(4) { CompletableFuture.supplyAsync { dispatch() } }.forEach { it.join() }

                sps(tenant).map { it.name } shouldContainExactly listOf("Product 0", "Product 1", "Product 2")
                actions().count { it == "sp.registered" } shouldBe 3
            }
        }

        test("an SP of the tenant's own under the same entity ID stays, and the product comes once the admin removes it") {
            Products().run {
                val wiki = product()
                val tenant = tenant()
                val own = tenant.acting { registerServiceProvider("Mine", spMetadata(entityId = ENTITY_ID).toByteArray(), ADMIN) }
                give(tenant, wiki)
                dispatch()

                state(tenant) shouldContainExactly listOf("CONFLICT")
                sps(tenant).single().run {
                    id shouldBe own
                    productId.shouldBeNull()
                }

                tenant.acting { removeServiceProvider(own, ADMIN) }
                dispatch()

                state(tenant) shouldContainExactly listOf("READY")
                sps(tenant).single().productId shouldBe wiki
            }
        }

        test("the admin of the tenant changes, removes and replaces no service provider of a product") {
            Products().run {
                val wiki = product()
                val tenant = tenant()
                give(tenant, wiki)
                dispatch()
                val sp = sps(tenant).single()

                shouldThrow<ManagedByProduct> { tenant.acting { changeSettings(sp.id, SpSettings(NameIdFormat.EMAIL), ADMIN) } }
                shouldThrow<ManagedByProduct> { tenant.acting { removeServiceProvider(sp.id, ADMIN) } }
                shouldThrow<EntityIdTaken> {
                    tenant.acting { registerServiceProvider("Mine", spMetadata(entityId = ENTITY_ID).toByteArray(), ADMIN) }
                }
                sps(tenant).single().version shouldBe sp.version
            }
        }
    })
