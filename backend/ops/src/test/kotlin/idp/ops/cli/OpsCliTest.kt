package idp.ops.cli

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.command.BootstrapServiceTenant
import idp.ops.CONTACT
import idp.ops.MASK
import idp.ops.OpsApplication
import idp.ops.OpsEnvironment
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
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.sql.Timestamp
import java.util.UUID

private const val IAM_ACTOR = "arn:aws:sts::123456789012:assumed-role/ops-cli/alice"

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

        fun submit(subdomain: String): UUID {
            cli.run(listOf("submit", "Acme", subdomain, CONTACT)) shouldBe 0
            return UUID.fromString(printed().substringAfterLast(' ')).also { out.reset() }
        }

        fun tenantOf(application: UUID): UUID =
            sql.queryForObject("SELECT tenant_id FROM platform.tenant_applications WHERE id = ?", UUID::class.java, application)!!

        fun statusOf(tenant: UUID): String? =
            sql.queryForObject("SELECT status FROM platform.tenants WHERE id = ?", String::class.java, tenant)

        context("operations") {
            test("submit, approve, suspend and resume work and are audited with the IAM actor") {
                val id = submit("cli")
                val tenant = tenantOf(id)

                cli.run(listOf("approve", id.toString())) shouldBe 0
                sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
                cli.run(listOf("suspend", tenant.toString())) shouldBe 0
                statusOf(tenant) shouldBe TenantStatus.SUSPENDED.name
                cli.run(listOf("resume", tenant.toString())) shouldBe 0
                statusOf(tenant) shouldBe TenantStatus.ACTIVE.name

                val records = environment.audit()
                records.map { it["action"] }.shouldContainExactly(
                    "tenant.application.submitted",
                    "tenant.approved",
                    "tenant.suspended",
                    "tenant.resumed",
                )
                records.forEach {
                    it["actor"] shouldBe IAM_ACTOR
                    it["tenant_id"] shouldBe tenant
                }
            }

            test("offboard prints the end of the waiting period, and cancel-offboarding takes the tenant back to suspended") {
                val tenant = tenantOf(submit("leaving"))
                sql.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)
                sql.update("DELETE FROM platform.operator_audit")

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

                cli.run(listOf("cancel-offboarding", tenant.toString())) shouldBe 0
                statusOf(tenant) shouldBe TenantStatus.SUSPENDED.name
                environment.audit().map { it["action"] }.shouldContainExactly("tenant.offboarding_started", "tenant.offboarding_cancelled")
                environment.audit().forEach { it["actor"] shouldBe IAM_ACTOR }
            }

            test("offboard is refused for an active tenant") {
                val tenant = tenantOf(submit("staying"))
                sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)

                cli.run(listOf("offboard", tenant.toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
                statusOf(tenant) shouldBe TenantStatus.ACTIVE.name
            }

            test("reinvite seals the address, starts the event and prints neither the address nor anything of the tenant") {
                val tenant = tenantOf(submit("reinvite"))
                sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
                sql.update("DELETE FROM platform.operator_audit")
                val address = "new.admin@acme.example"

                cli.run(listOf("reinvite", tenant.toString(), address)) shouldBe 0

                printed() shouldBe "reinvite requested for $tenant"
                val stored =
                    sql.queryForObject(
                        "SELECT contact_ciphertext FROM platform.admin_reinvites WHERE tenant_id = ?",
                        ByteArray::class.java,
                        tenant,
                    )!!
                String(stored, Charsets.ISO_8859_1) shouldNotContain address
                sql
                    .queryForObject(
                        "SELECT count(*) FROM platform.outbox WHERE tenant_id = ? AND event_type = ?",
                        Int::class.java,
                        tenant,
                        TenancyEvents.ADMIN_REINVITE_REQUESTED,
                    ) shouldBe 1
                val record = environment.audit().single()
                record["action"] shouldBe "tenant.admin_reinvite_requested"
                record["actor"] shouldBe IAM_ACTOR
                record.toString() shouldNotContain address
            }

            test("reinvite is refused for a tenant that is not active") {
                val tenant = tenantOf(submit("inactive"))

                cli.run(listOf("reinvite", tenant.toString(), CONTACT)) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
            }

            test("plan, grant, revoke and limit change the entitlements and are audited with the IAM actor") {
                val tenant = tenantOf(submit("entitled"))
                sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
                sql.update("DELETE FROM platform.operator_audit")

                cli.run(listOf("plan", tenant.toString(), "HUB")) shouldBe 0
                cli.run(listOf("grant", tenant.toString(), "GROUPS")) shouldBe 0
                cli.run(listOf("limit", tenant.toString(), "MAX_USERS", "500")) shouldBe 0
                printed().lines() shouldBe listOf("plan HUB for $tenant", "granted GROUPS to $tenant", "MAX_USERS of $tenant is 500")
                out.reset()

                cli.run(listOf("tenant", tenant.toString())) shouldBe 0
                printed() shouldContain "plan=HUB grants=[GROUPS] overrides={MAX_USERS=500}"
                printed() shouldContain "limits={MAX_USERS=500}"
                out.reset()

                cli.run(listOf("revoke", tenant.toString(), "GROUPS")) shouldBe 0
                cli.run(listOf("limit", tenant.toString(), "MAX_USERS", "clear")) shouldBe 0
                cli.run(listOf("plan", tenant.toString(), "FREE")) shouldBe 0
                printed().lines() shouldBe
                    listOf("revoked GROUPS from $tenant", "MAX_USERS of $tenant follows the plan", "plan FREE for $tenant")
                out.reset()

                cli.run(listOf("tenant", tenant.toString())) shouldBe 0
                printed() shouldContain "plan=FREE grants=[] overrides={} features=[] limits={MAX_USERS=100}"
                val records = environment.audit()
                records.map { it["action"] }.shouldContainExactly(
                    "tenant.plan_changed",
                    "tenant.feature_granted",
                    "tenant.limit_overridden",
                    "tenant.feature_grant_revoked",
                    "tenant.limit_override_cleared",
                    "tenant.plan_changed",
                )
                records.forEach {
                    it["actor"] shouldBe IAM_ACTOR
                    it["tenant_id"] shouldBe tenant
                }
            }

            listOf(
                listOf("plan", "HUB"),
                listOf("grant", "GROUPS"),
                listOf("revoke", "GROUPS"),
                listOf("limit", "MAX_USERS", "5"),
                listOf("limit", "MAX_USERS", "clear"),
            ).forEachIndexed { index, arguments ->
                test("'${arguments.joinToString(" ")}' is refused for a tenant that is neither active nor suspended") {
                    val tenant = tenantOf(submit("requested-$index"))
                    sql.update("DELETE FROM platform.operator_audit")

                    cli.run(listOf(arguments.first(), tenant.toString()) + arguments.drop(1)) shouldBe 1

                    err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
                    environment.audit().shouldBeEmpty()
                }
            }

            test("a negative limit is refused") {
                val tenant = tenantOf(submit("negative"))
                sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
                sql.update("DELETE FROM platform.operator_audit")

                cli.run(listOf("limit", tenant.toString(), "MAX_USERS", "-1")) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
                environment.audit().shouldBeEmpty()
            }

            test("reads print the same data as the API, with the mask only") {
                val id = submit("read")

                cli.run(listOf("application", id.toString())) shouldBe 0
                printed() shouldContain MASK
                printed() shouldNotContain CONTACT
                out.reset()

                cli.run(listOf("tenant", tenantOf(id).toString())) shouldBe 0
                printed() shouldContain "status=REQUESTED"
                printed() shouldNotContain "hcvault"
            }
        }

        context("failures") {
            test("a broken rule exits with 1 and names the rule, not the data") {
                submit("broken")

                cli.run(listOf("submit", "Acme", "broken", CONTACT)) shouldBe 1

                err.toString().trim() shouldBe "refused: SubdomainTaken"
            }

            test("a missing tenant exits with 1") {
                cli.run(listOf("suspend", UUID.randomUUID().toString())) shouldBe 1

                err.toString().trim() shouldBe "refused: TenancyNotFound"
            }

            test("a rejected contact does not reach the output") {
                cli.run(listOf("submit", "Acme", "contact", "secret-person")) shouldBe 1

                err.toString() shouldNotContain "secret-person"
            }

            listOf(
                emptyList(),
                listOf("delete-everything"),
                listOf("approve"),
                listOf("approve", "not-an-id"),
                listOf("approve", UUID.randomUUID().toString(), "extra"),
                listOf("reinvite", UUID.randomUUID().toString()),
                listOf("reinvite", "not-an-id", CONTACT),
                listOf("offboard"),
                listOf("cancel-offboarding", "not-an-id"),
                listOf("kms-check", "extra"),
                listOf("plan", UUID.randomUUID().toString()),
                listOf("plan", UUID.randomUUID().toString(), "GOLD"),
                listOf("plan", UUID.randomUUID().toString(), "hub"),
                listOf("plan", "not-an-id", "HUB"),
                listOf("grant", UUID.randomUUID().toString(), "TELEPATHY"),
                listOf("grant", UUID.randomUUID().toString()),
                listOf("revoke", UUID.randomUUID().toString(), "TELEPATHY"),
                listOf("revoke", "not-an-id", "GROUPS"),
                listOf("limit", UUID.randomUUID().toString(), "MAX_USERS"),
                listOf("limit", UUID.randomUUID().toString(), "MAX_SEATS", "5"),
                listOf("limit", UUID.randomUUID().toString(), "MAX_SEATS", "clear"),
                listOf("limit", UUID.randomUUID().toString(), "MAX_USERS", "many"),
                listOf("limit", UUID.randomUUID().toString(), "MAX_USERS", "99999999999999999999"),
                listOf("limit", "not-an-id", "MAX_USERS", "5"),
            ).forEach { arguments ->
                test("'${arguments.joinToString(" ")}' exits with 2 and prints the usage") {
                    cli.run(arguments) shouldBe 2

                    err.toString() shouldContain "usage"
                    environment.audit().shouldBeEmpty()
                }
            }
        }

        context("usage") {
            test("names the plans, features and limits the operations take") {
                cli.run(emptyList()) shouldBe 2

                err.toString().lines().map { it.trim() }.run {
                    this shouldContain "cli plan <tenant-id> <FREE|HUB>"
                    this shouldContain
                        "cli grant <tenant-id> <CONSOLE_USERS|CUSTOM_POLICY|CUSTOM_APPS|GROUPS|OUTBOUND_SCIM|DIRECTORY_IMPORT|CUSTOM_SUBDOMAIN>"
                    this shouldContain
                        "cli revoke <tenant-id> <CONSOLE_USERS|CUSTOM_POLICY|CUSTOM_APPS|GROUPS|OUTBOUND_SCIM|DIRECTORY_IMPORT|CUSTOM_SUBDOMAIN>"
                    this shouldContain "cli limit <tenant-id> <MAX_USERS> <value|clear>"
                }
            }
        }

        context("identity") {
            test("a failure to prove the actor stops the operation") {
                val anonymous = OpsCli(commands, queries, { error("STS is down") }, usePlatformKek, PrintStream(out), PrintStream(err))

                shouldThrow<IllegalStateException> { anonymous.run(listOf("submit", "Acme", "unproven", CONTACT)) }

                sql.queryForObject(
                    "SELECT count(*) FROM platform.tenant_applications WHERE requested_subdomain = 'unproven'",
                    Int::class.java,
                ) shouldBe 0
            }
        }

        context("bootstrap") {
            val fresh = OpsEnvironment()
            val other =
                SpringApplicationBuilder(OpsApplication::class.java)
                    .web(WebApplicationType.NONE)
                    .run(*fresh.settings, "--spring.profiles.active=local")
            val bootstrap =
                OpsCli(
                    other.getBean(CommandBus::class.java),
                    other.getBean(QueryBus::class.java),
                    CallerIdentity { IAM_ACTOR },
                    {},
                    PrintStream(out),
                    PrintStream(err),
                )

            afterSpec { other.close() }

            test("is refused for the role of the API") {
                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(Principal(Actor.Operator("oncall"), OperatorSecurityConfig.OPERATOR)) {
                        other.getBean(CommandBus::class.java).dispatch(BootstrapServiceTenant("Platform", CONTACT))
                    }
                }

                fresh.audit().map { it["action"] } shouldBe listOf("access.denied")
                fresh.sql.queryForObject("SELECT count(*) FROM platform.tenants", Int::class.java) shouldBe 0
            }

            test("requests and approves the service tenant alone, asks worker to set it up for ops, and a second run is refused") {
                fresh.sql.update("DELETE FROM platform.operator_audit")

                bootstrap.run(listOf("bootstrap", "Platform", CONTACT)) shouldBe 0

                val tenant = fresh.sql.queryForObject("SELECT tenant_id FROM platform.tenant_domains", UUID::class.java)!!
                val request =
                    fresh.sql.queryForMap("SELECT id, status, author, decided_by FROM platform.tenant_requests WHERE tenant_id = ?", tenant)
                printed() shouldBe "request ${request["id"]} tenant $tenant"
                request["status"] shouldBe "APPROVED"
                request["author"] shouldBe IAM_ACTOR
                request["decided_by"] shouldBe IAM_ACTOR
                fresh.sql.queryForObject(
                    "SELECT domain FROM platform.tenant_domains WHERE tenant_id = ?",
                    String::class.java,
                    tenant,
                ) shouldBe "ops-sso.idp.test"
                fresh.events(tenant).shouldContainExactlyInAnyOrder(TenancyEvents.APPROVED, TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED)
                fresh.audit().map { it["action"] }.shouldContainExactlyInAnyOrder("tenant.request_submitted", "tenant.approved")
                fresh.audit().forEach { it["actor"] shouldBe IAM_ACTOR }

                bootstrap.run(listOf("bootstrap", "Platform", CONTACT)) shouldBe 1

                err.toString().trim() shouldBe "refused: SubdomainTaken"
                fresh.events(tenant).shouldHaveSize(2)
                fresh.sql.queryForObject("SELECT count(*) FROM platform.tenants", Int::class.java) shouldBe 1
            }

            test("the service tenant keeps its plan") {
                fun serviceTenant() =
                    fresh.sql
                        .queryForList(
                            "SELECT tenant_id FROM platform.tenant_domains WHERE domain = 'ops-sso.idp.test'",
                            UUID::class.java,
                        ).singleOrNull()
                if (serviceTenant() == null) bootstrap.run(listOf("bootstrap", "Platform", CONTACT)) shouldBe 0
                val tenant = serviceTenant().shouldNotBeNull()
                fresh.sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
                err.reset()

                bootstrap.run(listOf("plan", tenant.toString(), "FREE")) shouldBe 1

                err.toString().trim() shouldBe "refused: ForbiddenTenantChange"
                fresh.sql.queryForObject("SELECT plan FROM platform.tenants WHERE id = ?", String::class.java, tenant) shouldBe "HUB"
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

                runCli(listOf("submit", "Acme", "oneoff", CONTACT), *fresh.settings, "--spring.profiles.active=local") shouldBe 0

                fresh.audit().map { it["actor"] } shouldBe listOf("local-operator")
            }
        }
    })
