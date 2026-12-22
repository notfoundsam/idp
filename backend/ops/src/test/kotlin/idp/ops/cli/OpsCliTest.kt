package idp.ops.cli

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.command.ApproveOperatorChange
import idp.audience.operator.application.command.ApproveRequest
import idp.audience.operator.application.command.BootstrapServiceTenant
import idp.audience.operator.application.command.BreakGlassAddOperator
import idp.audience.operator.application.command.CancelOperatorChange
import idp.audience.operator.application.command.OperatorChangeRequest
import idp.audience.operator.application.command.ReinviteServiceTenantAdmin
import idp.audience.operator.application.command.RejectOperatorChange
import idp.audience.operator.application.command.RejectRequest
import idp.audience.operator.application.command.RequestAdminReinvite
import idp.audience.operator.application.command.SubmitOperatorChange
import idp.ops.APPROVER_EMAIL
import idp.ops.CONTACT
import idp.ops.OpsApplication
import idp.ops.OpsEnvironment
import idp.ops.REQUEST_MASK
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.CallerIdentity
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.TenancyEvents
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.sql.Timestamp
import java.util.UUID

private const val IAM_ACTOR = "arn:aws:sts::123456789012:assumed-role/ops-cli/0123456789abcdef"
private const val LATER_RUN = "arn:aws:sts::123456789012:assumed-role/ops-cli/fedcba9876543210"
private const val APPROVER = APPROVER_EMAIL

class OpsCliTest :
    FunSpec({
        val environment = OpsEnvironment()
        val application =
            SpringApplicationBuilder(OpsApplication::class.java)
                .web(WebApplicationType.NONE)
                .run(*environment.settings, "--spring.profiles.active=local")
        val commands = application.getBean(CommandBus::class.java)
        val queries = application.getBean(QueryBus::class.java)
        val sql = environment.sql
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val kms = application.getBean(KeyManagementService::class.java)
        val usePlatformKek: () -> Unit = { kms.wrap(environment.platformKekUri, ByteArray(32)) }
        val cli = OpsCli(commands, queries, CallerIdentity { IAM_ACTOR }, usePlatformKek, PrintStream(out), PrintStream(err))

        afterSpec { application.close() }

        beforeTest {
            out.reset()
            err.reset()
            sql.update("DELETE FROM platform.operator_audit")
        }

        fun printed() = out.toString().trim()

        fun printedRequest(): UUID {
            val line = printed()
            line shouldMatch Regex("request [0-9a-f-]{36}")
            return UUID.fromString(line.substringAfter(' ')).also { out.reset() }
        }

        fun requestTenant(vararg extra: String): UUID {
            cli.run(listOf("request-tenant", "Acme", CONTACT, "FREE") + extra) shouldBe 0
            return printedRequest()
        }

        fun requestRow(id: UUID): Map<String, Any?> = sql.queryForMap("SELECT * FROM platform.tenant_requests WHERE id = ?", id)

        /** Through the bus as the API approves, since the CLI never does. */
        fun approveAsOperator(id: UUID) =
            SecurityContext.with(Principal(Actor.Operator(APPROVER), OperatorSecurityConfig.OPERATOR)) {
                commands.dispatch(ApproveRequest(id))
            }

        fun statusOf(tenant: UUID): String? =
            sql.queryForObject("SELECT status FROM platform.tenants WHERE id = ?", String::class.java, tenant)

        fun activate(tenant: UUID) = sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)

        /** An active FREE tenant, requested through the CLI and approved by another operator. */
        fun activeTenant(): UUID {
            val request = requestTenant()
            approveAsOperator(request)
            val tenant = requestRow(request)["tenant_id"] as UUID
            activate(tenant)
            sql.update("DELETE FROM platform.operator_audit")
            return tenant
        }

        context("requests") {
            test("request-tenant prints the request alone, stores what it was given and is audited with the IAM actor") {
                cli.run(
                    listOf(
                        "request-tenant",
                        "Acme Corp",
                        CONTACT,
                        "FREE",
                        "--subdomain",
                        "acme-corp",
                        "--customer-ref",
                        "CRM-42",
                        "--grant",
                        "CUSTOM_SUBDOMAIN",
                        "--grant",
                        "GROUPS",
                        "--limit",
                        "MAX_USERS=500",
                    ),
                ) shouldBe 0
                val id = printedRequest()

                val row = requestRow(id)
                row["kind"] shouldBe "CREATE"
                row["status"] shouldBe "PENDING"
                row["author"] shouldBe IAM_ACTOR
                row["company_name"] shouldBe "Acme Corp"
                row["customer_ref"] shouldBe "CRM-42"
                row["subdomain"] shouldBe "acme-corp"
                row["plan"] shouldBe "FREE"
                (row["grants"] as java.sql.Array).array.shouldBeInstanceOf<Array<*>>().toSet() shouldBe setOf("CUSTOM_SUBDOMAIN", "GROUPS")
                row["overrides"].toString() shouldContain "\"MAX_USERS\": 500"
                row["contact_domain"] shouldBe "acme.example"
                val record = environment.audit().single()
                record["action"] shouldBe "tenant.request_submitted"
                record["actor"] shouldBe IAM_ACTOR
                record.toString() shouldNotContain CONTACT
            }

            test("request-tenant without options gives a generated subdomain") {
                val id = requestTenant()

                requestRow(id)["subdomain"].toString() shouldMatch Regex("t-[a-z2-9]{8}")
            }

            test("request and requests print the request with the domain of the contact alone") {
                val id = requestTenant("--customer-ref", "CRM-7")

                cli.run(listOf("request", id.toString())) shouldBe 0
                printed() shouldContain "id=$id kind=CREATE status=PENDING author=$IAM_ACTOR tenantId=null company=Acme customerRef=CRM-7"
                printed() shouldContain "contact=$REQUEST_MASK"
                printed() shouldContain "to={plan=FREE grants=[] overrides={}}"
                printed() shouldContain "approvals=[]/1"
                printed() shouldNotContain CONTACT
                out.reset()

                cli.run(listOf("requests", "PENDING")) shouldBe 0
                printed().lines().first() shouldContain "id=$id "
                printed() shouldNotContain CONTACT
                out.reset()

                cli.run(listOf("requests")) shouldBe 0
                printed().lines().first() shouldContain "id=$id "
                out.reset()

                cli.run(listOf("requests", "CANCELLED")) shouldBe 0
                printed() shouldNotContain "id=$id "
            }

            test("an approved request shows its approver and its tenant") {
                val id = requestTenant()
                approveAsOperator(id)

                cli.run(listOf("request", id.toString())) shouldBe 0

                printed() shouldContain "status=APPROVED"
                printed() shouldContain "tenantId=${requestRow(id)["tenant_id"]}"
                printed() shouldContain "approvals=[$APPROVER]/1 decidedBy=$APPROVER"
                printed() shouldContain "reason=none"
            }

            test("a rejected request shows that it has a reason, never the reason, since the output reaches the logs") {
                val id = requestTenant()
                SecurityContext.with(Principal(Actor.Operator(APPROVER), OperatorSecurityConfig.OPERATOR)) {
                    commands.dispatch(RejectRequest(id, "Customer in arrears"))
                }

                cli.run(listOf("request", id.toString())) shouldBe 0
                cli.run(listOf("requests", "REJECTED")) shouldBe 0

                printed() shouldContain "status=REJECTED"
                printed() shouldContain "reason=given"
                printed() shouldNotContain "arrears"
            }

            test("request-entitlements asks for the whole target state, and request-reinvite for a new admin") {
                val tenant = activeTenant()

                cli.run(listOf("request-entitlements", tenant.toString(), "HUB", "--limit", "MAX_USERS=5")) shouldBe 0
                val entitlements = printedRequest()
                cli.run(listOf("request-reinvite", tenant.toString(), CONTACT)) shouldBe 0
                val reinvite = printedRequest()

                requestRow(entitlements).run {
                    get("kind") shouldBe "ENTITLEMENTS"
                    get("plan") shouldBe "HUB"
                    get("from_plan") shouldBe "FREE"
                    get("overrides").toString() shouldContain "\"MAX_USERS\": 5"
                }
                requestRow(reinvite).run {
                    get("kind") shouldBe "REINVITE"
                    get("tenant_id") shouldBe tenant
                    get("contact_domain") shouldBe "acme.example"
                }
                environment.events(reinvite).shouldBeEmpty()
                environment.audit().map { it["action"] } shouldBe listOf("tenant.request_submitted", "tenant.request_submitted")
                environment.audit().forEach { it["actor"] shouldBe IAM_ACTOR }
                environment.audit().toString() shouldNotContain CONTACT
            }

            test("cancel ends a pending request of the CLI actor") {
                val id = requestTenant()

                cli.run(listOf("cancel", id.toString())) shouldBe 0

                printed() shouldBe "cancelled $id"
                requestRow(id)["status"] shouldBe "CANCELLED"
                environment.audit().map { it["action"] } shouldBe listOf("tenant.request_submitted", "tenant.request_cancelled")
            }

            test("a later run of the CLI cancels a request an earlier run submitted, and the journal names each run") {
                val id = requestTenant()
                val later = OpsCli(commands, queries, CallerIdentity { LATER_RUN }, usePlatformKek, PrintStream(out), PrintStream(err))

                later.run(listOf("cancel", id.toString())) shouldBe 0

                requestRow(id)["status"] shouldBe "CANCELLED"
                requestRow(id)["author"] shouldBe IAM_ACTOR
                requestRow(id)["via_cli"] shouldBe true
                requestRow(id)["decided_by"] shouldBe LATER_RUN
                environment.audit().map { it["action"] to it["actor"] } shouldBe
                    listOf("tenant.request_submitted" to IAM_ACTOR, "tenant.request_cancelled" to LATER_RUN)
            }

            test("cancel of a request by another operator is refused") {
                val tenant = activeTenant()
                val id =
                    SecurityContext.with(Principal(Actor.Operator(APPROVER), OperatorSecurityConfig.OPERATOR)) {
                        commands.dispatch(RequestAdminReinvite(tenant, CONTACT))
                    }

                cli.run(listOf("cancel", id.toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenRequestChange"
                requestRow(id)["status"] shouldBe "PENDING"
            }

            test("a subdomain on a plan without CUSTOM_SUBDOMAIN, and none on HUB, are refused") {
                cli.run(listOf("request-tenant", "Acme", CONTACT, "FREE", "--subdomain", "acme")) shouldBe 1
                cli.run(listOf("request-tenant", "Acme", CONTACT, "HUB")) shouldBe 1

                err.toString().trim().lines() shouldBe listOf("refused: InvalidRequest", "refused: InvalidRequest")
                environment.audit().shouldBeEmpty()
            }

            test("a negative limit, an unknown status and an unknown request are refused") {
                val tenant = activeTenant()

                cli.run(listOf("request-entitlements", tenant.toString(), "FREE", "--limit", "MAX_USERS=-1")) shouldBe 1
                cli.run(listOf("requests", "WAITING")) shouldBe 1
                cli.run(listOf("request", UUID.randomUUID().toString())) shouldBe 1

                err.toString().trim().lines() shouldBe
                    listOf("refused: InvalidRequest", "refused: InvalidRequest", "refused: TenantRequestNotFound")
                environment.audit().shouldBeEmpty()
            }

            test("request-reinvite is refused for a tenant that is not active") {
                val request = requestTenant()
                approveAsOperator(request)

                cli.run(listOf("request-reinvite", requestRow(request)["tenant_id"].toString(), CONTACT)) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
            }
        }

        context("lifecycle") {
            test("suspend and resume work and are audited with the IAM actor") {
                val tenant = activeTenant()

                cli.run(listOf("suspend", tenant.toString())) shouldBe 0
                statusOf(tenant) shouldBe TenantStatus.SUSPENDED.name
                cli.run(listOf("resume", tenant.toString())) shouldBe 0
                statusOf(tenant) shouldBe TenantStatus.ACTIVE.name

                val records = environment.audit()
                records.map { it["action"] }.shouldContainExactly("tenant.suspended", "tenant.resumed")
                records.forEach {
                    it["actor"] shouldBe IAM_ACTOR
                    it["tenant_id"] shouldBe tenant
                }
            }

            test("offboard prints the end of the waiting period, and cancel-offboarding takes the tenant back to suspended") {
                val tenant = activeTenant()
                sql.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)

                cli.run(listOf("offboard", tenant.toString())) shouldBe 0
                val after =
                    sql.queryForObject(
                        "SELECT offboarding_after FROM platform.tenants WHERE id = ?",
                        Timestamp::class.java,
                        tenant,
                    )!!
                printed() shouldBe "offboarding $tenant, deletion after ${after.toInstant()}"
                out.reset()

                cli.run(listOf("tenant", tenant.toString())) shouldBe 0
                printed() shouldContain "status=OFFBOARDING"
                printed() shouldContain "offboardingAfter=${after.toInstant()}"
                printed() shouldContain "plan=FREE grants=[] overrides={}"
                printed() shouldNotContain "hcvault"

                cli.run(listOf("cancel-offboarding", tenant.toString())) shouldBe 0
                statusOf(tenant) shouldBe TenantStatus.SUSPENDED.name
                environment.audit().map { it["action"] }.shouldContainExactly("tenant.offboarding_started", "tenant.offboarding_cancelled")
                environment.audit().forEach { it["actor"] shouldBe IAM_ACTOR }
            }

            test("offboard is refused for an active tenant") {
                val tenant = activeTenant()

                cli.run(listOf("offboard", tenant.toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
                statusOf(tenant) shouldBe TenantStatus.ACTIVE.name
            }
        }

        context("failures") {
            test("a broken rule exits with 1 and names the rule, not the data") {
                requestTenant("--subdomain", "broken", "--grant", "CUSTOM_SUBDOMAIN")

                cli.run(listOf("request-tenant", "Acme", CONTACT, "FREE", "--subdomain", "broken", "--grant", "CUSTOM_SUBDOMAIN")) shouldBe
                    1

                err.toString().trim() shouldBe "refused: SubdomainTaken"
            }

            test("a missing tenant exits with 1") {
                cli.run(listOf("suspend", UUID.randomUUID().toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: TenancyNotFound"
            }

            test("a rejected contact does not reach the output") {
                cli.run(listOf("request-tenant", "Acme", "secret-person", "FREE")) shouldBe 1

                err.toString() shouldNotContain "secret-person"
            }

            test("the break-glass is refused without a service tenant, so it reaches no customer tenant") {
                val customer = activeTenant()

                cli.run(listOf("reinvite-service-admin", CONTACT)) shouldBe 1

                err.toString().trim() shouldBe "refused: ServiceTenantNotFound"
                sql.queryForObject(
                    "SELECT count(*) FROM platform.tenant_requests WHERE tenant_id = ? AND kind = 'REINVITE'",
                    Int::class.java,
                    customer,
                ) shouldBe 0
                environment.audit().shouldBeEmpty()
            }

            val id = UUID.randomUUID().toString()
            listOf(
                emptyList(),
                listOf("delete-everything"),
                listOf("request-tenant", "Acme", CONTACT),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "extra"),
                listOf("request-tenant", "Acme", CONTACT, "GOLD"),
                listOf("request-tenant", "Acme", CONTACT, "free"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--subdomain"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--subdomain", "a", "--subdomain", "b"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--customer-ref", "a", "--customer-ref", "b"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--color", "red"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--grant", "TELEPATHY"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--limit", "MAX_USERS"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--limit", "MAX_SEATS=5"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--limit", "MAX_USERS=many"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--limit", "MAX_USERS=99999999999999999999"),
                listOf("request-tenant", "Acme", CONTACT, "FREE", "--limit", "MAX_USERS=1", "--limit", "MAX_USERS=2"),
                listOf("request-entitlements", id),
                listOf("request-entitlements", "not-an-id", "HUB"),
                listOf("request-entitlements", id, "GOLD"),
                listOf("request-entitlements", id, "HUB", "--subdomain", "acme"),
                listOf("request-entitlements", id, "HUB", "--grant"),
                listOf("request-reinvite", id),
                listOf("request-reinvite", "not-an-id", CONTACT),
                listOf("requests", "PENDING", "extra"),
                listOf("requests", "--status", "PENDING"),
                listOf("request"),
                listOf("request", "not-an-id"),
                listOf("cancel", "not-an-id"),
                listOf("cancel", id, "extra"),
                listOf("reinvite-service-admin"),
                listOf("reinvite-service-admin", "Platform", CONTACT),
                listOf("offboard"),
                listOf("cancel-offboarding", "not-an-id"),
                listOf("kms-check", "extra"),
                listOf("operators", "extra"),
                listOf("break-glass-add", "Olga Operator"),
                listOf("break-glass-add", "Olga", "Operator", "olga@platform.example"),
                listOf("break-glass-reenrol"),
                listOf("break-glass-reenrol", "not-an-id"),
                listOf("break-glass-reenrol", id, "extra"),
            ).forEach { arguments ->
                test("'${arguments.joinToString(" ")}' exits with 2 and prints the usage") {
                    cli.run(arguments) shouldBe 2

                    err.toString() shouldContain "usage"
                    environment.audit().shouldBeEmpty()
                }
            }

            listOf(
                listOf("submit", "Acme", "acme", CONTACT),
                listOf("approve", id),
                listOf("reject", id, "no"),
                listOf("application", id),
                listOf("plan", id, "HUB"),
                listOf("grant", id, "GROUPS"),
                listOf("revoke", id, "GROUPS"),
                listOf("limit", id, "MAX_USERS", "5"),
                listOf("reinvite", id, CONTACT),
                listOf("operator-change", "ADD", "Olga Operator", "olga@platform.example"),
                listOf("approve-operator-change", id),
            ).forEach { arguments ->
                test("the operation '${arguments.first()}' is gone: it exits with 2 and prints the usage") {
                    cli.run(arguments) shouldBe 2

                    err.toString() shouldContain "usage"
                    err.toString().lines().map { it.trim().split(' ').getOrNull(1) } shouldNotContain arguments.first()
                    environment.audit().shouldBeEmpty()
                }
            }
        }

        context("usage") {
            test("names the plans, features and limits the requests take") {
                cli.run(emptyList()) shouldBe 2

                val features = "<CONSOLE_USERS|CUSTOM_POLICY|CUSTOM_APPS|GROUPS|OUTBOUND_SCIM|DIRECTORY_IMPORT|CUSTOM_SUBDOMAIN>"
                err.toString().lines().map { it.trim() }.run {
                    this shouldContain
                        "cli request-tenant <company> <contact> <FREE|HUB> [--subdomain <subdomain>] [--customer-ref <reference>] " +
                        "[--grant $features]... [--limit <MAX_USERS>=<value>]..."
                    this shouldContain
                        "cli request-entitlements <tenant-id> <FREE|HUB> [--grant $features]... [--limit <MAX_USERS>=<value>]..."
                    this shouldContain "cli request-reinvite <tenant-id> <contact>"
                    this shouldContain "cli requests [status]"
                    this shouldContain "cli request <request-id>"
                    this shouldContain "cli cancel <request-id>"
                    this shouldContain "cli reinvite-service-admin <contact>"
                    this shouldContain "cli operators"
                    this shouldContain "cli break-glass-add <display-name> <email>"
                    this shouldContain "cli break-glass-reenrol <operator-id>"
                    this shouldContain "cli kms-check"
                }
            }
        }

        context("identity") {
            test("a failure to prove the actor stops the operation") {
                val anonymous = OpsCli(commands, queries, { error("STS is down") }, usePlatformKek, PrintStream(out), PrintStream(err))

                shouldThrow<IllegalStateException> { anonymous.run(listOf("request-tenant", "Unproven", CONTACT, "FREE")) }

                sql.queryForObject(
                    "SELECT count(*) FROM platform.tenant_requests WHERE company_name = 'Unproven'",
                    Int::class.java,
                ) shouldBe 0
            }
        }

        context("bootstrap and break-glass") {
            val fresh = OpsEnvironment()
            val other =
                SpringApplicationBuilder(OpsApplication::class.java)
                    .web(WebApplicationType.NONE)
                    .run(*fresh.settings, "--spring.profiles.active=local")
            val otherCommands = other.getBean(CommandBus::class.java)
            val bootstrap =
                OpsCli(
                    otherCommands,
                    other.getBean(QueryBus::class.java),
                    CallerIdentity { IAM_ACTOR },
                    {},
                    PrintStream(out),
                    PrintStream(err),
                )

            afterSpec { other.close() }

            fun serviceTenant() =
                fresh.sql
                    .queryForList(
                        "SELECT tenant_id FROM platform.tenant_domains WHERE domain = 'ops-sso.idp.test'",
                        UUID::class.java,
                    ).singleOrNull()

            /** The service tenant, bootstrapped once for the tests below and active as `worker` would leave it. */
            fun activeServiceTenant(): UUID {
                if (serviceTenant() == null) bootstrap.run(listOf("bootstrap", "Platform", CONTACT)) shouldBe 0
                val tenant = serviceTenant().shouldNotBeNull()
                fresh.sql.update(
                    "UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ? AND status <> 'ACTIVE'",
                    tenant,
                )
                fresh.sql.update("DELETE FROM platform.operator_audit")
                out.reset()
                err.reset()
                return tenant
            }

            test("bootstrap is refused for the role of the API") {
                fresh.sql.update("DELETE FROM platform.operator_audit")

                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(Principal(Actor.Operator("oncall"), OperatorSecurityConfig.OPERATOR)) {
                        otherCommands.dispatch(BootstrapServiceTenant("Platform", CONTACT))
                    }
                }

                fresh.audit().map { it["action"] } shouldBe listOf("access.denied")
                fresh.sql.queryForObject("SELECT count(*) FROM platform.tenant_requests WHERE author = 'oncall'", Int::class.java) shouldBe
                    0
            }

            // On a database of its own: the tests around it bootstrap theirs, in whatever order they run.
            test("requests and approves the service tenant alone, asks worker to set it up for ops, and a second run is refused") {
                val own = OpsEnvironment()
                SpringApplicationBuilder(OpsApplication::class.java)
                    .web(WebApplicationType.NONE)
                    .run(*own.settings, "--spring.profiles.active=local")
                    .use { context ->
                        val first =
                            OpsCli(
                                context.getBean(CommandBus::class.java),
                                context.getBean(QueryBus::class.java),
                                CallerIdentity { IAM_ACTOR },
                                {},
                                PrintStream(out),
                                PrintStream(err),
                            )

                        first.run(listOf("bootstrap", "Platform", CONTACT)) shouldBe 0

                        val tenant = own.sql.queryForObject("SELECT tenant_id FROM platform.tenant_domains", UUID::class.java)!!
                        val request =
                            own.sql.queryForMap(
                                "SELECT id, status, author, decided_by FROM platform.tenant_requests WHERE tenant_id = ?",
                                tenant,
                            )
                        printed() shouldBe "request ${request["id"]} tenant $tenant"
                        request["status"] shouldBe "APPROVED"
                        request["author"] shouldBe IAM_ACTOR
                        request["decided_by"] shouldBe IAM_ACTOR
                        own.sql.queryForObject(
                            "SELECT domain FROM platform.tenant_domains WHERE tenant_id = ?",
                            String::class.java,
                            tenant,
                        ) shouldBe "ops-sso.idp.test"
                        own.events(tenant).shouldContainExactlyInAnyOrder(TenancyEvents.APPROVED, TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED)
                        own.audit().map { it["action"] }.shouldContainExactlyInAnyOrder("tenant.request_submitted", "tenant.approved")
                        own.audit().forEach { it["actor"] shouldBe IAM_ACTOR }

                        first.run(listOf("bootstrap", "Platform", CONTACT)) shouldBe 1

                        err.toString().trim() shouldBe "refused: SubdomainTaken"
                        own.events(tenant).shouldHaveSize(2)
                        own.sql.queryForObject("SELECT count(*) FROM platform.tenants", Int::class.java) shouldBe 1
                    }
            }

            test("the service tenant keeps its plan") {
                val tenant = activeServiceTenant()

                bootstrap.run(listOf("request-entitlements", tenant.toString(), "FREE")) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
                fresh.sql.queryForObject("SELECT plan FROM platform.tenants WHERE id = ?", String::class.java, tenant) shouldBe "HUB"
            }

            test("reinvite-service-admin re-invites an admin of the service tenant at once, audited under its own action") {
                val tenant = activeServiceTenant()
                val address = "new.operator@platform.example"

                bootstrap.run(listOf("reinvite-service-admin", address)) shouldBe 0

                val id = printedRequest()
                fresh.sql.queryForMap("SELECT * FROM platform.tenant_requests WHERE id = ?", id).run {
                    get("kind") shouldBe "REINVITE"
                    get("status") shouldBe "APPROVED"
                    get("tenant_id") shouldBe tenant
                    get("author") shouldBe IAM_ACTOR
                    get("decided_by") shouldBe IAM_ACTOR
                    String(get("contact_ciphertext") as ByteArray, Charsets.ISO_8859_1) shouldNotContain address
                }
                fresh.events(id) shouldBe listOf(TenancyEvents.ADMIN_REINVITE_REQUESTED)
                val record = fresh.audit().single()
                record["action"] shouldBe "tenant.service_admin_reinvited"
                record["actor"] shouldBe IAM_ACTOR
                record["tenant_id"] shouldBe tenant
                record.toString() shouldNotContain address
                err.toString() shouldNotContain address
            }

            test("reinvite-service-admin is refused for the role of the API, which goes through requests") {
                activeServiceTenant()

                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(Principal(Actor.Operator("oncall"), OperatorSecurityConfig.OPERATOR)) {
                        otherCommands.dispatch(ReinviteServiceTenantAdmin(CONTACT))
                    }
                }

                fresh.audit().map { it["action"] } shouldBe listOf("access.denied")
                fresh.sql.queryForObject(
                    "SELECT count(*) FROM platform.tenant_requests WHERE kind = 'REINVITE' AND author = 'oncall'",
                    Int::class.java,
                ) shouldBe 0
            }
        }

        context("operators and the break-glass") {
            val own = OpsEnvironment()
            val context =
                SpringApplicationBuilder(OpsApplication::class.java)
                    .web(WebApplicationType.NONE)
                    .run(*own.settings, "--spring.profiles.active=local")
            val ownCommands = context.getBean(CommandBus::class.java)
            val glass =
                OpsCli(
                    ownCommands,
                    context.getBean(QueryBus::class.java),
                    CallerIdentity { IAM_ACTOR },
                    {},
                    PrintStream(out),
                    PrintStream(err),
                )

            afterSpec { context.close() }

            beforeTest { own.sql.update("DELETE FROM platform.operator_audit") }

            fun operatorRow(id: UUID) = own.sql.queryForMap("SELECT * FROM platform.operators WHERE id = ?", id)

            fun printedOperator(): UUID {
                val line = printed()
                line shouldMatch Regex("operator [0-9a-f-]{36} invited")
                return UUID.fromString(line.split(' ')[1]).also { out.reset() }
            }

            fun enrolled(id: UUID) =
                own.sql.update(
                    "UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL, version = version + 1 WHERE id = ?",
                    id,
                )

            // In order: with one approval required, the quorum is two operators, and the tests below fill it.
            var first: UUID? = null

            test("break-glass-add invites an operator, asks worker to mail the link and is audited with the IAM actor") {
                glass.run(listOf("break-glass-add", "Olga Operator", "Olga@Platform.example")) shouldBe 0
                val id = printedOperator().also { first = it }

                operatorRow(id).run {
                    get("display_name") shouldBe "Olga Operator"
                    get("email") shouldBe "olga@platform.example"
                    get("status") shouldBe "INVITED"
                    get("added_by") shouldBe IAM_ACTOR
                    get("added_via") shouldBe "BREAK_GLASS"
                }
                own.events(id) shouldBe listOf("operator.enrolment_requested")
                own.audit().map { it["action"] to it["actor"] } shouldBe listOf("operator.break_glass_added" to IAM_ACTOR)
            }

            test("operators lists each operator with its address and status, and writes no record") {
                glass.run(listOf("operators")) shouldBe 0

                printed() shouldContain "id=$first name=Olga Operator email=olga@platform.example status=INVITED invitedUntil="
                printed() shouldContain "addedVia=BREAK_GLASS"
                own.audit().shouldBeEmpty()
            }

            test("a taken name or an invalid address exits with 1 and names the rule alone") {
                glass.run(listOf("break-glass-add", "Someone Else", "olga@platform.example")) shouldBe 1
                err.toString().trim() shouldBe "refused: OperatorNameTaken"
                err.reset()

                glass.run(listOf("break-glass-add", "Someone Else", "not an address")) shouldBe 1
                err.toString().trim() shouldBe "refused: InvalidOperator"
                own.audit().shouldBeEmpty()
            }

            test("break-glass-add is refused once as many operators as the quorum can log in or enrol") {
                glass.run(listOf("break-glass-add", "Pavel Operator", "pavel@platform.example")) shouldBe 0
                printedOperator()

                glass.run(listOf("break-glass-add", "Third Operator", "third@platform.example")) shouldBe 1

                err.toString().trim() shouldBe "refused: BreakGlassNotNeeded"
                own.sql.queryForObject("SELECT count(*) FROM platform.operators", Int::class.java) shouldBe 2
                own.audit().map { it["action"] } shouldBe listOf("operator.break_glass_added")
            }

            test("break-glass-reenrol invites again while too few operators are active, and is refused once enough are") {
                val id = checkNotNull(first)
                enrolled(id)

                glass.run(listOf("break-glass-reenrol", id.toString())) shouldBe 0

                printed() shouldBe "operator $id invited again"
                operatorRow(id)["status"] shouldBe "INVITED"
                own.audit().map { it["action"] to it["actor"] } shouldBe listOf("operator.break_glass_reenrolled" to IAM_ACTOR)
                own.sql
                    .queryForList("SELECT id FROM platform.operators", UUID::class.java)
                    .forEach { enrolled(checkNotNull(it)) }
                err.reset()

                glass.run(listOf("break-glass-reenrol", id.toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: BreakGlassNotNeeded"
                operatorRow(id)["status"] shouldBe "ACTIVE"
            }

            test("break-glass-reenrol of an unknown operator exits with 1") {
                glass.run(listOf("break-glass-reenrol", UUID.randomUUID().toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: OperatorNotFound"
            }

            test("the role of the CLI is refused on every operator change, and the API role on the break-glass") {
                val operator = checkNotNull(first)
                val cliPrincipal = Principal(Actor.Operator(IAM_ACTOR), OperatorSecurityConfig.OPERATOR_CLI)
                val apiPrincipal = Principal(Actor.Operator(operator.toString()), OperatorSecurityConfig.OPERATOR)

                listOf(
                    SubmitOperatorChange(OperatorChangeRequest.ADD, "Mallory", "mallory@platform.example"),
                    SubmitOperatorChange(OperatorChangeRequest.REENROL, operatorId = operator),
                    ApproveOperatorChange(UUID.randomUUID()),
                    RejectOperatorChange(UUID.randomUUID(), "no"),
                    CancelOperatorChange(UUID.randomUUID()),
                ).forEach { message ->
                    shouldThrow<AccessDeniedException> { SecurityContext.with(cliPrincipal) { ownCommands.dispatch(message) } }
                }
                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(
                        apiPrincipal,
                    ) { ownCommands.dispatch(BreakGlassAddOperator("Mallory", "mallory@platform.example")) }
                }

                own.audit().map { it["action"] } shouldBe List(6) { "access.denied" }
                own.sql.queryForObject("SELECT count(*) FROM platform.operator_changes", Int::class.java) shouldBe 0
            }
        }

        context("kms check") {
            test("encrypts with the platform KEK, without proving an actor or writing to the audit") {
                val unproven = OpsCli(commands, queries, { error("STS is down") }, usePlatformKek, PrintStream(out), PrintStream(err))

                unproven.run(listOf("kms-check")) shouldBe 0

                printed() shouldBe "platform KEK usable"
                environment.audit().shouldBeEmpty()
            }

            test("a KEK the CLI may not use exits with 3 and names the failure alone") {
                val other = environment.root.createKey("other-${UUID.randomUUID()}")
                val usesOther: () -> Unit = { kms.wrap(other, ByteArray(32)) }
                val refused = OpsCli(commands, queries, CallerIdentity { IAM_ACTOR }, usesOther, PrintStream(out), PrintStream(err))

                refused.run(listOf("kms-check")) shouldBe 3

                err.toString().trim() shouldBe "kms unavailable: KeyManagementUnavailableException"
                printed() shouldBe ""
            }

            test("a one-off run reaches the platform KEK, and exits with 3 while KMS is unreachable") {
                val local = "--spring.profiles.active=local"
                val unreachable =
                    environment.settings.filterNot { it.startsWith("--OPENBAO_ADDRESS=") } + "--OPENBAO_ADDRESS=http://127.0.0.1:1"

                runCli(listOf("kms-check"), *environment.settings, local) shouldBe 0
                runCli(listOf("kms-check"), *unreachable.toTypedArray(), local) shouldBe 3
            }
        }

        context("one-off run") {
            test("needs no server, and the local profile acts as the fixed operator") {
                val fresh = OpsEnvironment()

                runCli(listOf("request-tenant", "Acme", CONTACT, "FREE"), *fresh.settings, "--spring.profiles.active=local") shouldBe 0

                fresh.audit().map { it["actor"] } shouldBe listOf("local-operator")
            }
        }
    })
