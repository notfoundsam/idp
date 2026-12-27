package idp.ops.cli

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.command.ApproveOperatorChange
import idp.audience.operator.application.command.ApproveRequest
import idp.audience.operator.application.command.BreakGlassAddOperator
import idp.audience.operator.application.command.BreakGlassGrantApprover
import idp.audience.operator.application.command.CancelOperatorChange
import idp.audience.operator.application.command.OperatorChangeKind
import idp.audience.operator.application.command.RejectOperatorChange
import idp.audience.operator.application.command.RejectRequest
import idp.audience.operator.application.command.RequestAdminReinvite
import idp.audience.operator.application.command.SubmitOperatorChange
import idp.audience.operator.application.command.VetoOperatorChange
import idp.audience.operator.application.command.VetoRequest
import idp.ops.APPROVER_EMAIL
import idp.ops.CONTACT
import idp.ops.OpsApplication
import idp.ops.OpsEnvironment
import idp.ops.REQUEST_MASK
import idp.ops.replaced
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.CallerIdentity
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.TenantStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import java.util.UUID

private const val IAM_ACTOR = "arn:aws:sts::123456789012:assumed-role/ops-cli/0123456789abcdef"
private const val LATER_RUN = "arn:aws:sts::123456789012:assumed-role/ops-cli/fedcba9876543210"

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
        val approver = environment.operatorSession(APPROVER_EMAIL)
        val approverId = (approver.actor as Actor.Operator).name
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
            SecurityContext.with(approver) {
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
                printed() shouldContain "to={plan=FREE grants=[] overrides={} products=[]}"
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
                printed() shouldContain "approvals=[$approverId]/1 decidedBy=$approverId"
                printed() shouldContain "reason=none"
            }

            test("a rejected request shows that it has a reason, never the reason, since the output reaches the logs") {
                val id = requestTenant()
                SecurityContext.with(approver) {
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
                    SecurityContext.with(approver) {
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
                listOf("offboard"),
                listOf("cancel-offboarding", "not-an-id"),
                listOf("kms-check", "extra"),
                listOf("operators", "extra"),
                listOf("break-glass-add", "Olga Operator"),
                listOf("break-glass-add", "Olga", "Operator", "olga@platform.example"),
                listOf("break-glass-reenrol"),
                listOf("break-glass-reenrol", "not-an-id"),
                listOf("break-glass-reenrol", id, "extra"),
                listOf("break-glass-grant-approver"),
                listOf("break-glass-grant-approver", "not-an-id"),
                listOf("break-glass-grant-approver", id, "extra"),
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
                listOf("bootstrap", "Platform", CONTACT),
                listOf("reinvite-service-admin", CONTACT),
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
                    this shouldContain "cli operators"
                    this shouldContain "cli break-glass-add <display-name> <email>"
                    this shouldContain "cli break-glass-reenrol <operator-id>"
                    this shouldContain "cli break-glass-grant-approver <operator-id>"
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

            /** Every test starts without operators, so each runs alone and in any order. */
            beforeTest {
                listOf(
                    "operator_audit",
                    "operator_change_approvals",
                    "operator_changes",
                    "operator_enrolments",
                    "operator_passkeys",
                    "operators",
                ).forEach { own.sql.update("DELETE FROM platform.$it") }
            }

            fun operatorRow(id: UUID) = own.sql.queryForMap("SELECT * FROM platform.operators WHERE id = ?", id)

            fun printedOperator(): UUID {
                val line = printed()
                line shouldMatch Regex("operator [0-9a-f-]{36} invited")
                return UUID.fromString(line.split(' ')[1]).also { out.reset() }
            }

            fun added(
                displayName: String,
                email: String,
            ): UUID {
                glass.run(listOf("break-glass-add", displayName, email)) shouldBe 0
                return printedOperator()
            }

            fun enrolled(id: UUID) =
                own.sql.update(
                    "UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL, version = version + 1 WHERE id = ?",
                    id,
                )

            fun refusedAsNotNeeded(count: Int) {
                err.toString().trim() shouldBe
                    "refused: BreakGlassNotNeeded\n" +
                    "$count operators can already log in or enrol, enough for 1 approvals: submit an operator change in ops instead"
            }

            test("break-glass-add invites an operator, asks worker to mail the link and the alert, and is audited with the IAM actor") {
                val id = added("Olga Operator", "Olga@Platform.example")

                operatorRow(id).run {
                    get("display_name") shouldBe "Olga Operator"
                    get("email") shouldBe "olga@platform.example"
                    get("status") shouldBe "INVITED"
                    get("added_by") shouldBe IAM_ACTOR
                    get("added_via") shouldBe "BREAK_GLASS"
                }
                own.events(id) shouldContainExactlyInAnyOrder listOf("operator.enrolment_requested", "operator.alert")
                own.audit().map { it["action"] to it["actor"] } shouldBe listOf("operator.break_glass_added" to IAM_ACTOR)
            }

            test("operators lists each operator with its address and status, and writes no record") {
                val id = added("Olga Operator", "olga@platform.example")
                own.sql.update("DELETE FROM platform.operator_audit")

                glass.run(listOf("operators")) shouldBe 0

                printed() shouldContain "id=$id name=Olga Operator email=olga@platform.example status=INVITED invitedUntil="
                printed() shouldContain "addedVia=BREAK_GLASS"
                printed() shouldContain "approver=false approverSince=null"
                own.audit().shouldBeEmpty()
            }

            test("a taken name or an invalid address exits with 1 and names the rule alone") {
                added("Olga Operator", "olga@platform.example")
                own.sql.update("DELETE FROM platform.operator_audit")

                glass.run(listOf("break-glass-add", "Someone Else", "olga@platform.example")) shouldBe 1
                err.toString().trim() shouldBe "refused: OperatorNameTaken"
                err.reset()

                glass.run(listOf("break-glass-add", "Someone Else", "not an address")) shouldBe 1
                err.toString().trim() shouldBe "refused: InvalidOperator"
                own.audit().shouldBeEmpty()
            }

            test("break-glass-add of an address outside the corporate domains exits with 1, names the rule alone and adds nobody") {
                listOf("olga@other.example", "olga@sub.platform.example").forEach { email ->
                    glass.run(listOf("break-glass-add", "Olga Operator", email)) shouldBe 1
                    err.toString().trim() shouldBe "refused: OperatorEmailDomainRefused"
                    err.reset()
                }

                own.sql.queryForObject("SELECT count(*) FROM platform.operators", Int::class.java) shouldBe 0
                own.audit().shouldBeEmpty()
            }

            test("break-glass-add is refused once as many operators as the quorum can log in or enrol, and points to an operator change") {
                added("Olga Operator", "olga@platform.example")
                added("Pavel Operator", "pavel@platform.example")
                own.sql.update("DELETE FROM platform.operator_audit")

                glass.run(listOf("break-glass-add", "Third Operator", "third@platform.example")) shouldBe 1

                refusedAsNotNeeded(2)
                own.sql.queryForObject("SELECT count(*) FROM platform.operators", Int::class.java) shouldBe 2
                own.audit().shouldBeEmpty()
            }

            test("break-glass-reenrol invites again an operator of a quorum of two who lost every passkey") {
                val id = added("Olga Operator", "olga@platform.example").also(::enrolled)
                added("Pavel Operator", "pavel@platform.example").also(::enrolled)
                own.sql.update("DELETE FROM platform.operator_audit")

                glass.run(listOf("break-glass-reenrol", id.toString())) shouldBe 0

                printed() shouldBe "operator $id invited again"
                operatorRow(id)["status"] shouldBe "INVITED"
                own.audit().map { it["action"] to it["actor"] } shouldBe listOf("operator.break_glass_reenrolled" to IAM_ACTOR)
            }

            test("break-glass-reenrol is refused once enough operators besides the target are active") {
                val id = added("Olga Operator", "olga@platform.example").also(::enrolled)
                added("Pavel Operator", "pavel@platform.example").also(::enrolled)
                own.sql.update(
                    """
                    INSERT INTO platform.operators (id, display_name, email, status, sessions_valid_after, added_by, added_via)
                    VALUES (gen_random_uuid(), 'Third Operator', 'third@platform.example', 'ACTIVE', now(), 'test', 'BREAK_GLASS')
                    """,
                )

                glass.run(listOf("break-glass-reenrol", id.toString())) shouldBe 1

                refusedAsNotNeeded(2)
                operatorRow(id)["status"] shouldBe "ACTIVE"
            }

            test("break-glass-grant-approver makes an operator an approver, and operators shows since when") {
                val id = added("Olga Operator", "olga@platform.example").also(::enrolled)
                own.sql.update("DELETE FROM platform.operator_audit")

                glass.run(listOf("break-glass-grant-approver", id.toString())) shouldBe 0

                printed() shouldBe "operator $id is an approver"
                val since = (operatorRow(id)["approver_since"] as Timestamp).toInstant()
                operatorRow(id)["approver"] shouldBe true
                own.audit().map { it["action"] to it["actor"] } shouldBe listOf("operator.break_glass_approver_granted" to IAM_ACTOR)
                out.reset()
                glass.run(listOf("operators")) shouldBe 0
                printed() shouldContain "approver=true approverSince=$since"
            }

            test("break-glass-grant-approver is refused once as many approvers as the quorum can log in or enrol") {
                val olga = added("Olga Operator", "olga@platform.example").also(::enrolled)
                val pavel = added("Pavel Operator", "pavel@platform.example")
                val third = UUID.randomUUID()
                own.sql.update(
                    """
                    INSERT INTO platform.operators (id, display_name, email, status, sessions_valid_after, added_by, added_via)
                    VALUES (?, 'Third Operator', 'third@platform.example', 'ACTIVE', now(), 'test', 'BREAK_GLASS')
                    """,
                    third,
                )
                listOf(olga, pavel).forEach { glass.run(listOf("break-glass-grant-approver", it.toString())) shouldBe 0 }
                own.sql.update("DELETE FROM platform.operator_audit")

                glass.run(listOf("break-glass-grant-approver", third.toString())) shouldBe 1

                err.toString().trim() shouldBe
                    "refused: BreakGlassNotNeeded\n" +
                    "2 approvers can already log in or enrol, enough for 1 approvals: submit an operator change in ops instead"
                operatorRow(third)["approver"] shouldBe false
                own.audit().shouldBeEmpty()
            }

            test("break-glass-grant-approver never goes past the cap of approvers, and says so") {
                repeat(5) { index ->
                    own.sql.update(
                        """
                        INSERT INTO platform.operators (id, display_name, email, status, invited_until, sessions_valid_after, added_by,
                            added_via, approver, approver_since)
                        VALUES (gen_random_uuid(), 'Expired $index', 'expired-$index@platform.example', 'INVITED',
                            now() - interval '1 hour', now() - interval '4 days', 'test', 'BREAK_GLASS', true, now() - interval '4 days')
                        """,
                    )
                }
                val id = added("Olga Operator", "olga@platform.example")
                own.sql.update("DELETE FROM platform.operator_audit")

                glass.run(listOf("break-glass-grant-approver", id.toString())) shouldBe 1

                err.toString().trim() shouldBe
                    "refused: ApproverCapReached\n5 operators are approvers already, as many as idp.ops.max-approvers allows"
                operatorRow(id)["approver"] shouldBe false
                own.audit().shouldBeEmpty()
            }

            test("break-glass-grant-approver of an unknown operator or an approver exits with 1") {
                glass.run(listOf("break-glass-grant-approver", UUID.randomUUID().toString())) shouldBe 1
                err.toString().trim() shouldBe "refused: OperatorNotFound"
                err.reset()
                val id = added("Olga Operator", "olga@platform.example")
                glass.run(listOf("break-glass-grant-approver", id.toString())) shouldBe 0

                glass.run(listOf("break-glass-grant-approver", id.toString())) shouldBe 1
                err.toString().trim() shouldBe "refused: ForbiddenChange"
            }

            test("every break-glass runs outside the working hours and alerts, while a request there waits for them") {
                own.moveTo(
                    LocalDate
                        .now(ZoneOffset.UTC)
                        .with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
                        .atTime(12, 0)
                        .toInstant(ZoneOffset.UTC),
                )
                val closed =
                    SpringApplicationBuilder(OpsApplication::class.java)
                        .web(WebApplicationType.NONE)
                        .initializers(
                            ApplicationContextInitializer<ConfigurableApplicationContext> {
                                it.beanFactory.registerSingleton("clock", own.clock)
                            },
                        ).run(
                            *replaced(
                                own.settings,
                                "--spring.profiles.active=local",
                                "--OPS_WORKING_HOURS_START=10:00",
                                "--OPS_WORKING_HOURS_END=15:00",
                                "--OPS_WORKING_HOURS_DAYS=MON-FRI",
                            ),
                        )

                try {
                    val late =
                        OpsCli(
                            closed.getBean(CommandBus::class.java),
                            closed.getBean(QueryBus::class.java),
                            CallerIdentity { IAM_ACTOR },
                            {},
                            PrintStream(out),
                            PrintStream(err),
                        )
                    late.run(listOf("request-tenant", "Acme", CONTACT, "FREE")) shouldBe 1
                    err.toString() shouldContain "refused: OutsideWorkingHours\n"

                    late.run(listOf("break-glass-add", "Olga Operator", "olga@platform.example")) shouldBe 0
                    val id = printedOperator().also(::enrolled)
                    late.run(listOf("break-glass-grant-approver", id.toString())) shouldBe 0
                    late.run(listOf("break-glass-reenrol", id.toString())) shouldBe 0

                    own.audit().map { it["action"] } shouldContainExactlyInAnyOrder
                        listOf(
                            "operator.break_glass_added",
                            "operator.break_glass_approver_granted",
                            "operator.break_glass_reenrolled",
                        )
                    own.events(id).count { it == "operator.alert" } shouldBe 3
                } finally {
                    closed.close()
                    own.clock.offset = Duration.ZERO
                }
            }

            test("break-glass-reenrol of an unknown operator exits with 1") {
                glass.run(listOf("break-glass-reenrol", UUID.randomUUID().toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: OperatorNotFound"
            }

            test("the role of the CLI is refused on every operator change, and the API role on the break-glass") {
                val operator = added("Olga Operator", "olga@platform.example").also(::enrolled)
                own.sql.update("DELETE FROM platform.operator_audit")
                val cliPrincipal = Principal(Actor.Operator(IAM_ACTOR), OperatorSecurityConfig.OPERATOR_CLI)
                val apiPrincipal = Principal(Actor.Operator(operator.toString()), OperatorSecurityConfig.OPERATOR)

                listOf(
                    SubmitOperatorChange(OperatorChangeKind.ADD, "Mallory", "mallory@platform.example"),
                    SubmitOperatorChange(OperatorChangeKind.REENROL, operatorId = operator),
                    ApproveOperatorChange(UUID.randomUUID()),
                    RejectOperatorChange(UUID.randomUUID(), "no"),
                    CancelOperatorChange(UUID.randomUUID()),
                    VetoOperatorChange(UUID.randomUUID(), "no"),
                    VetoRequest(UUID.randomUUID(), "no"),
                ).forEach { message ->
                    shouldThrow<AccessDeniedException> { SecurityContext.with(cliPrincipal) { ownCommands.dispatch(message) } }
                }
                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(
                        apiPrincipal,
                    ) { ownCommands.dispatch(BreakGlassAddOperator("Mallory", "mallory@platform.example")) }
                }
                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(apiPrincipal) { ownCommands.dispatch(BreakGlassGrantApprover(operator)) }
                }

                own.audit().map { it["action"] } shouldBe List(9) { "access.denied" }
                own.sql.queryForObject("SELECT count(*) FROM platform.operator_changes", Int::class.java) shouldBe 0
            }
        }

        context("working hours") {
            test("request-tenant, request-entitlements and request-reinvite are refused outside them with the next opening") {
                val closed =
                    SpringApplicationBuilder(OpsApplication::class.java)
                        .web(WebApplicationType.NONE)
                        .initializers(
                            ApplicationContextInitializer<ConfigurableApplicationContext> {
                                it.beanFactory.registerSingleton("clock", environment.clock)
                            },
                        ).run(
                            *replaced(
                                environment.settings,
                                "--spring.profiles.active=local",
                                "--OPS_WORKING_HOURS_START=10:00",
                                "--OPS_WORKING_HOURS_END=15:00",
                                "--OPS_WORKING_HOURS_DAYS=MON-FRI",
                            ),
                        )
                val saturday = LocalDate.now(ZoneOffset.UTC).with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
                val opening = saturday.plusDays(2).atTime(10, 0).toInstant(ZoneOffset.UTC)
                environment.moveTo(saturday.atTime(12, 0).toInstant(ZoneOffset.UTC))
                val tenant = UUID.randomUUID().toString()
                val requests = "SELECT count(*) FROM platform.tenant_requests"
                val before = sql.queryForObject(requests, Int::class.java)

                closed.use {
                    val late =
                        OpsCli(
                            it.getBean(CommandBus::class.java),
                            it.getBean(QueryBus::class.java),
                            CallerIdentity { IAM_ACTOR },
                            usePlatformKek,
                            PrintStream(out),
                            PrintStream(err),
                        )
                    listOf(
                        listOf("request-tenant", "Acme", CONTACT, "FREE"),
                        listOf("request-entitlements", tenant, "HUB"),
                        listOf("request-reinvite", tenant, CONTACT),
                    ).forEach { operation ->
                        err.reset()
                        late.run(operation) shouldBe 1
                        err.toString().trim().lines() shouldBe
                            listOf(
                                "refused: OutsideWorkingHours",
                                "Requests and approvals wait for the working hours, which open next at $opening",
                            )
                    }
                    sql.queryForObject(requests, Int::class.java) shouldBe before
                    environment.audit().shouldBeEmpty()
                    late.run(listOf("requests")) shouldBe 0
                    late.run(listOf("cancel", UUID.randomUUID().toString())) shouldBe 1
                    err
                        .toString()
                        .trim()
                        .lines()
                        .last() shouldBe "refused: TenantRequestNotFound"
                }
                environment.clock.offset = Duration.ZERO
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
