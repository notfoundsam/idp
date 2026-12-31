package idp.architecture

import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.base.DescribedPredicate.not
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage
import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.domain.JavaModifier
import com.tngtech.archunit.core.domain.JavaPackage
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.CompositeArchRule
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.Message
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.security.SecurityConfig

/** Every rule takes the root package, so the same rule runs on the code and on its fixture. */
object ArchitectureRules {
    val contexts = listOf("tenancy", "identity", "authentication", "federation", "audit", "operators", "catalog", "outbound")
    val audiences = listOf("login", "account", "admin", "operator", "product", "scim")

    val contextGraph =
        mapOf(
            "tenancy" to emptySet(),
            "identity" to emptySet(),
            "audit" to emptySet(),
            "operators" to emptySet(),
            "catalog" to emptySet(),
            "authentication" to setOf("identity"),
            "federation" to setOf("authentication", "identity"),
            "outbound" to setOf("identity", "federation"),
        )

    /** Tables shared by design list `sharedkernel` as an owner. Every jOOQ table must appear here. */
    val tableOwners =
        mapOf(
            "Tenants" to listOf("tenancy", "sharedkernel"),
            "TenantDomains" to listOf("tenancy", "sharedkernel"),
            "TenantFeatureGrants" to listOf("tenancy", "sharedkernel"),
            "TenantLimitOverrides" to listOf("tenancy", "sharedkernel"),
            "TenantApplications" to listOf("tenancy"),
            "AdminReinvites" to listOf("tenancy"),
            "TenantProducts" to listOf("tenancy"),
            "TenantRequests" to listOf("tenancy"),
            "TenantRequestApprovals" to listOf("tenancy"),
            "OperatorAudit" to listOf("audit"),
            "Operators" to listOf("operators"),
            "OperatorPasskeys" to listOf("operators"),
            "OperatorEnrolments" to listOf("operators"),
            "OperatorChanges" to listOf("operators"),
            "OperatorChangeApprovals" to listOf("operators"),
            "CatalogProducts" to listOf("catalog"),
            "CatalogProductKeys" to listOf("catalog"),
            "CatalogChanges" to listOf("catalog"),
            "CatalogChangeApprovals" to listOf("catalog"),
            "AuditEntries" to listOf("audit"),
            "TenantKeys" to listOf("sharedkernel"),
            "UserKeys" to listOf("sharedkernel"),
            "Outbox" to listOf("sharedkernel"),
            "ProcessedEvents" to listOf("sharedkernel"),
            "ScheduledLocks" to listOf("sharedkernel"),
            "Users" to listOf("identity"),
            "UserProfiles" to listOf("identity"),
            "DirectoryTokens" to listOf("identity"),
            "UserImports" to listOf("identity"),
            "Groups" to listOf("identity"),
            "GroupMembers" to listOf("identity"),
            "Invitations" to listOf("identity"),
            "PasswordResets" to listOf("identity"),
            "EmailChanges" to listOf("identity"),
            "EmailChangeNotices" to listOf("identity"),
            "PasswordCredentials" to listOf("identity"),
            "TotpCredentials" to listOf("identity"),
            "RecoveryCodes" to listOf("identity"),
            "PasskeyCredentials" to listOf("identity"),
            "PasskeyChallenges" to listOf("identity"),
            "DeviceCodes" to listOf("identity"),
            "TenantPolicies" to listOf("authentication"),
            "SsoSessions" to listOf("authentication"),
            "TrustedDevices" to listOf("authentication"),
            "Flows" to listOf("authentication"),
            "SamlIdentity" to listOf("federation"),
            "SamlSigningKeys" to listOf("federation"),
            "ServiceProviders" to listOf("federation"),
            "SpAcsEndpoints" to listOf("federation"),
            "SpAssignments" to listOf("federation"),
            "SpGroupAssignments" to listOf("federation"),
            "SamlRequests" to listOf("federation"),
            "SamlRequestIds" to listOf("federation"),
            "SubjectIdentifiers" to listOf("federation"),
            "ScimConnections" to listOf("outbound"),
            "ScimAccounts" to listOf("outbound"),
        )

    /** Names below the root package. Reaching a message without a principal is a decision, so it is written down here. */
    val publicMessages =
        setOf(
            "audience.login.application.command.StartFlow",
            "audience.login.application.query.GetFlow",
            "audience.login.application.command.SubmitLogin",
            "audience.login.application.command.SubmitPassword",
            "audience.login.application.command.SubmitTotp",
            "audience.login.application.command.SubmitRecoveryCode",
            "audience.login.application.command.BeginPasskeyLogin",
            "audience.login.application.command.SubmitPasskey",
            "audience.login.application.command.BeginTotpEnrollment",
            "audience.login.application.command.ConfirmTotpEnrollment",
            "audience.login.application.command.BeginPasskeyEnrollment",
            "audience.login.application.command.FinishPasskeyEnrollment",
            "audience.login.application.command.CompleteFlow",
            "audience.login.application.command.BeginDevicePasskey",
            "audience.login.application.command.FinishDevicePasskey",
            "audience.login.application.command.recovery.AcceptInvitation",
            "audience.login.application.command.recovery.RequestPasswordReset",
            "audience.login.application.command.recovery.ConfirmPasswordReset",
            "audience.login.application.command.recovery.ConfirmEmailChange",
            "audience.account.application.command.Logout",
            "audience.operator.application.command.BeginOperatorLogin",
            "audience.operator.application.command.FinishOperatorLogin",
            "audience.operator.application.command.BeginOperatorEnrolment",
            "audience.operator.application.command.FinishOperatorEnrolment",
            "audience.product.application.query.GetSigningKeys",
        )

    /** Names below the root package of the commands of `admin` and `account` that take an old login, and why. */
    val withoutFreshAuthentication =
        mapOf(
            "audience.account.application.command.Logout" to "protective: ends the own session at once",
            "audience.admin.application.command.EndAllSessions" to "protective: ends every session of the tenant at once",
            "audience.admin.application.command.IssueActivationLinks" to "recovers a user without an email, whom no mail reaches",
            "audience.admin.application.command.IssueResetLink" to "recovers a user without an email, whom no mail reaches",
            "audience.admin.application.command.EndUserSessions" to "protective: ends the sessions of a user at once",
            "audience.admin.application.command.BlockUser" to "protective: stops a user at once",
            "audience.account.application.command.ChangePassword" to "asks for the current password instead",
            "audience.admin.application.command.UnblockUser" to "gives no access the user did not have",
            "audience.admin.application.command.ResendInvitation" to "gives no access the invitation did not give",
            "audience.admin.application.command.UnassignUsers" to "takes access away",
            "audience.admin.application.command.StartKeyRotation" to "publishes the next key, which signs nothing until completed",
            "audience.admin.application.command.RevokeDirectoryToken" to "takes access away",
            "audience.admin.application.command.CancelUserImport" to "protective: stops an import at once",
            "audience.admin.application.command.CreateGroup" to
                "opens nothing until it has members and services, and each of those needs a fresh login",
            "audience.admin.application.command.ChangeGroup" to "changes a name, and no access",
            "audience.admin.application.command.RemoveGroupMembers" to "takes access away",
            "audience.admin.application.command.UnassignGroups" to "takes access away",
        )

    /** Names below the root package of the messages of `admin` that every plan may send, and why. */
    val freeAdminMessages =
        mapOf(
            "audience.admin.application.command.BlockUser" to "protective: stops a user at once",
            "audience.admin.application.command.UnblockUser" to "gives no access the user did not have",
            "audience.admin.application.command.ResetMfa" to "recovers a user who lost a factor",
            "audience.admin.application.command.ResendInvitation" to "recovers a user the product created",
            "audience.admin.application.command.IssueActivationLinks" to "recovers a user without an email, whom no mail reaches",
            "audience.admin.application.command.IssueResetLink" to "recovers a user without an email, whom no mail reaches",
            "audience.admin.application.command.EndUserSessions" to "protective: ends the sessions of a user at once",
            "audience.admin.application.command.EndAllSessions" to "protective: ends every session of the tenant at once",
            "audience.admin.application.command.DemoteToUser" to "protective: takes the admin role away",
            "audience.admin.application.command.EraseUser" to "the right to erasure holds on every plan",
            "audience.admin.application.command.RemoveServiceProvider" to "protective: an SP no longer trusted gets no more assertions",
            "audience.admin.application.command.UnassignUsers" to "protective: takes access away",
            "audience.admin.application.command.RevokeDirectoryToken" to "protective: stops the directory at once",
            "audience.admin.application.command.CancelUserImport" to "protective: stops an import at once",
            "audience.admin.application.command.DisconnectDirectory" to
                "frees users and groups that a directory the tenant left would keep fixed",
            "audience.admin.application.command.DeleteGroup" to "protective: takes the access of its members away",
            "audience.admin.application.command.RemoveGroupMembers" to "protective: takes access away",
            "audience.admin.application.command.UnassignGroups" to "protective: takes access away",
            "audience.admin.application.command.ResetPolicy" to "leaves a policy saved under a former plan",
            "audience.admin.application.command.StartKeyRotation" to "keeps the signing key of every plan fresh",
            "audience.admin.application.command.CompleteKeyRotation" to "keeps the signing key of every plan fresh",
            "audience.admin.application.query.FindUserByLogin" to "reads only",
            "audience.admin.application.query.GetUserCard" to "reads only",
            "audience.admin.application.query.ListUsers" to "reads only",
            "audience.admin.application.query.GetPolicy" to "reads only",
            "audience.admin.application.query.ListServiceProviders" to "reads only",
            "audience.admin.application.query.GetServiceProvider" to "reads only",
            "audience.admin.application.query.GetAssignedUsers" to "reads only",
            "audience.admin.application.query.ListSigningKeys" to "reads only",
            "audience.admin.application.query.ListGroups" to "reads only",
            "audience.admin.application.query.GetDirectory" to "reads only",
            "audience.admin.application.query.GetLatestUserImport" to "reads only",
            "audience.admin.application.query.GetGroup" to "reads only",
            "audience.admin.application.query.ListGroupMembers" to "reads only",
            "audience.admin.application.query.GetAssignedGroups" to "reads only",
            "audience.admin.application.query.ReadJournal" to "reads only",
            "audience.admin.application.query.GetProvisioning" to "reads only",
            "audience.admin.application.command.PauseProvisioning" to "stops what an admin started under a former plan",
            "audience.admin.application.command.RemoveProvisioning" to "protective: a service no longer trusted gets no more users",
            "audience.admin.application.query.GetEntitlements" to "tells the console what the plan gives",
            "audience.admin.application.query.GetOverview" to "reads only",
        )

    /**
     * Names below the root package of the commands of `operator` that submit or approve a tenant request or an operator change. Their
     * handlers call [WORKING_HOURS_CHECK] first, so nothing is submitted or approved outside the working hours.
     */
    val workingHoursCommands =
        setOf(
            "audience.operator.application.command.SubmitTenantRequest",
            "audience.operator.application.command.RequestEntitlements",
            "audience.operator.application.command.RequestAdminReinvite",
            "audience.operator.application.command.ApproveRequest",
            "audience.operator.application.command.SubmitOperatorChange",
            "audience.operator.application.command.ApproveOperatorChange",
            "audience.operator.application.command.SubmitCatalogChange",
            "audience.operator.application.command.ApproveCatalogChange",
        )

    /** Names below the root package of the other commands of `operator`, which work at any hour, and why. */
    val anyHourOperatorCommands =
        mapOf(
            "audience.operator.application.command.RejectRequest" to "stops a request",
            "audience.operator.application.command.RejectCatalogChange" to "stops a change",
            "audience.operator.application.command.CancelCatalogChange" to "stops a change",
            "audience.operator.application.command.VetoCatalogChange" to "stops a change",
            "audience.operator.application.command.SuspendProduct" to "protective: stops a product at once",
            "audience.operator.application.command.RevokeProductKey" to "protective: takes a key away at once",
            "audience.operator.application.command.CancelRequest" to "stops a request",
            "audience.operator.application.command.RejectOperatorChange" to "stops a change",
            "audience.operator.application.command.CancelOperatorChange" to "stops a change",
            "audience.operator.application.command.VetoOperatorChange" to "stops a scheduled change, whose time comes at any hour",
            "audience.operator.application.command.VetoRequest" to "stops a scheduled re-invite, whose time comes at any hour",
            "audience.operator.application.command.BreakGlassAddOperator" to "recovers from a lockout, which can happen at any hour",
            "audience.operator.application.command.BreakGlassReenrolOperator" to "recovers from a lockout, which can happen at any hour",
            "audience.operator.application.command.BreakGlassGrantApprover" to "recovers from a lockout, which can happen at any hour",
            "audience.operator.application.command.BeginOperatorLogin" to "logs in",
            "audience.operator.application.command.FinishOperatorLogin" to "logs in",
            "audience.operator.application.command.BeginOperatorEnrolment" to "enrols the passkey of an approved invitation",
            "audience.operator.application.command.FinishOperatorEnrolment" to "enrols the passkey of an approved invitation",
            "audience.operator.application.command.BeginPasskeyAddition" to "the own passkeys give no power over anyone else",
            "audience.operator.application.command.AddPasskey" to "the own passkeys give no power over anyone else",
            "audience.operator.application.command.RemovePasskey" to "the own passkeys give no power over anyone else",
            "audience.operator.application.command.SuspendTenant" to "protective: stops a tenant at once",
            "audience.operator.application.command.ResumeTenant" to "gives back no more than the suspension took",
            "audience.operator.application.command.OffboardTenant" to "deletes only after a grace that the customer can cancel",
            "audience.operator.application.command.CancelOffboarding" to "protective: keeps the data of a tenant",
        )

    /** Matched by name alone, so the fixture brings a check of its own. */
    private const val WORKING_HOURS_CHECK = "ensureOpen"

    private const val JOOQ_SCHEMAS = """db\.jooq\.(platform|tenant)\.tables"""
    private const val CONTROLLER = "org.springframework.stereotype.Controller"

    private fun composite(rules: List<ArchRule>): ArchRule =
        rules.drop(1).fold(CompositeArchRule.of(rules.first())) { all, rule -> all.and(rule) }

    private fun contextPackages(root: String) = contexts.map { "$root.$it.." }.toTypedArray()

    private fun audiencePackages(root: String) = audiences.map { "$root.audience.$it.." }.toTypedArray()

    private fun internalsOf(
        root: String,
        context: String,
    ) = arrayOf("$root.$context.domain..", "$root.$context.adapters..")

    /** `app` serves the SAML protocol adapter, so it alone may wire `federation.adapters.saml`. */
    private fun contextApi(root: String): ArchRule =
        composite(
            contexts.map { context ->
                noClasses()
                    .that()
                    .resideOutsideOfPackages("$root.$context..", "$root.app..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(*internalsOf(root, context))
            } +
                noClasses()
                    .that()
                    .resideInAPackage("$root.app..")
                    .should()
                    .dependOnClassesThat(
                        resideInAnyPackage(*contexts.flatMap { internalsOf(root, it).toList() }.toTypedArray())
                            .and(not(resideInAPackage("$root.federation.adapters.saml.."))),
                    ),
        )

    private fun contextGraph(root: String): ArchRule =
        composite(
            contextGraph.flatMap { (context, allowed) ->
                (contexts - context - allowed).map { other ->
                    noClasses()
                        .that()
                        .resideInAPackage("$root.$context..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("$root.$other..")
                }
            },
        )

    private fun sharedKernelIndependent(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage("$root.sharedkernel..", "$root.db..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(*contextPackages(root), "$root.audience..")

    private fun domainPurity(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAPackage("$root..domain..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("org.springframework..", "org.jooq..", "java.sql..", "javax.sql..")

    private fun awsSdk(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAPackage("$root..")
            .and()
            .resideOutsideOfPackage("$root.sharedkernel..adapter.aws..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("software.amazon..")

    /** Whoever opens a connection of its own passes the check of the address and the proxy by. OpenBao is an address of configuration. */
    private fun outgoingHttp(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAPackage("$root..")
            .and()
            .resideOutsideOfPackages("$root.outbound.adapters.http..", "$root.sharedkernel.crypto.adapter..", "$root.healthcheck..")
            .should()
            .dependOnClassesThat(
                resideInAPackage("java.net.http..").or(
                    describe("are a connection of a URL") {
                        it.name == "java.net.URLConnection" || it.name == "java.net.HttpURLConnection"
                    },
                ),
            )

    /** A service of a customer answers when it likes, and only `worker` has the threads and the way out of the network for that. */
    private fun callingOnlyInWorker(root: String): ArchRule =
        noClasses()
            .that()
            .resideOutsideOfPackages("$root.worker..", "$root.outbound..")
            .should()
            .dependOnClassesThat()
            .haveNameMatching("""${Regex.escape(root)}\.outbound\.application\.OutboundSync(\$.*)?""")

    private fun contextsIgnoreAudiences(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage(*contextPackages(root))
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.audience..")

    private fun audienceIsolation(root: String): ArchRule =
        composite(
            audiences.map { audience ->
                noClasses()
                    .that()
                    .resideInAPackage("$root.audience.$audience..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(*audiencePackages(root).filterNot { it.endsWith(".$audience..") }.toTypedArray())
            },
        )

    private fun deployableAudiences(root: String): ArchRule =
        composite(
            listOf(
                noClasses()
                    .that()
                    .resideInAPackage("$root.app..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAPackage("$root.audience.operator.."),
                noClasses()
                    .that()
                    .resideInAPackage("$root.ops..")
                    .should()
                    .dependOnClassesThat()
                    .resideInAnyPackage(
                        "$root.audience.login..",
                        "$root.audience.account..",
                        "$root.audience.admin..",
                        "$root.audience.product..",
                        "$root.audience.scim..",
                    ),
            ),
        )

    private fun noControllersInContexts(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage(*contextPackages(root))
            .and()
            .resideOutsideOfPackage("$root.federation.adapters.saml..")
            .should()
            .beMetaAnnotatedWith(CONTROLLER)

    private fun workerAndMigratorIsolation(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage("$root.worker..", "$root.migrator..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$root.audience..", "$root.sharedkernel.bus..")

    private fun noMessagesInContexts(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage(*contextPackages(root))
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.sharedkernel.bus..")

    private fun throttleOnlyInApp(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage("$root.ops..", "$root.worker..", "$root.migrator..", "$root.audience.operator..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.sharedkernel.throttle..")

    /** A `SecurityConfig` holds data only, so an audience declares it as an object or with a no-argument constructor. */
    private fun instanceOf(config: JavaClass): SecurityConfig {
        val type = config.reflect()
        val singleton = type.fields.firstOrNull { it.name == "INSTANCE" }?.get(null)
        return (singleton ?: type.getDeclaredConstructor().newInstance()) as SecurityConfig
    }

    private fun securityConfigsOf(audience: JavaPackage): List<SecurityConfig> =
        audience.classesInPackageTree
            .filter { it.isAssignableTo(SecurityConfig::class.java) && !it.isInterface }
            .map(::instanceOf)

    private fun audienceOf(
        message: JavaClass,
        root: String,
    ): JavaPackage {
        val name = message.packageName.removePrefix("$root.audience.").substringBefore('.')
        return generateSequence(message.getPackage()) { it.parent.orElse(null) }.first { it.name == "$root.audience.$name" }
    }

    private fun listedInSecurityConfig(root: String) =
        object : ArchCondition<JavaClass>("be listed in the SecurityConfig of their audience") {
            override fun check(
                message: JavaClass,
                events: ConditionEvents,
            ) {
                val listed = securityConfigsOf(audienceOf(message, root)).flatMap { it.permissions.keys }
                if (listed.none { it.java.name == message.name }) {
                    events.add(SimpleConditionEvent.violated(message, "${message.name} is not in a SecurityConfig of its audience"))
                }
            }
        }

    private fun audienceMessages(root: String): ArchRule =
        classes()
            .that()
            .resideInAPackage("$root.audience..")
            .and()
            .areAssignableTo(Message::class.java)
            .and()
            .areNotInterfaces()
            .should(listedInSecurityConfig(root))

    private fun publicListed(root: String) =
        object : ArchCondition<JavaClass>("make public only the messages in publicMessages") {
            override fun check(
                config: JavaClass,
                events: ConditionEvents,
            ) {
                val public = instanceOf(config).permissions.filterValues { it == null }.keys
                val listed = publicMessages.map { "$root.$it" }.toSet()
                (public.map { it.java.name } - listed).forEach {
                    events.add(SimpleConditionEvent.violated(config, "$it is public but missing from publicMessages"))
                }
            }
        }

    private fun publicMessagesListed(root: String): ArchRule =
        classes()
            .that()
            .resideInAPackage("$root.audience..")
            .and()
            .areAssignableTo(SecurityConfig::class.java)
            .and()
            .areNotInterfaces()
            .should(publicListed(root))

    private fun freshOrListed(root: String) =
        object : ArchCondition<JavaClass>("need a fresh login or be listed in withoutFreshAuthentication") {
            override fun check(
                command: JavaClass,
                events: ConditionEvents,
            ) {
                val listed = withoutFreshAuthentication.keys.map { "$root.$it" }
                if (!command.isAssignableTo(RequiresFreshAuthentication::class.java) && command.name !in listed) {
                    events.add(SimpleConditionEvent.violated(command, "${command.name} needs a fresh login or a reason to take an old one"))
                }
            }
        }

    /** A new command of `admin` or `account` decides whether a stolen session alone may run it. */
    private fun freshAuthentication(root: String): ArchRule =
        classes()
            .that()
            .resideInAnyPackage("$root.audience.admin..", "$root.audience.account..")
            .and()
            .areAssignableTo(Command::class.java)
            .and()
            .areNotInterfaces()
            .should(freshOrListed(root))

    private fun featureOrListed(root: String) =
        object : ArchCondition<JavaClass>("need a feature or be listed in freeAdminMessages") {
            override fun check(
                message: JavaClass,
                events: ConditionEvents,
            ) {
                val listed = freeAdminMessages.keys.map { "$root.$it" }
                if (!message.isAnnotatedWith(RequiresFeature::class.java) && message.name !in listed) {
                    events.add(SimpleConditionEvent.violated(message, "${message.name} needs a feature or a reason to be free"))
                }
            }
        }

    /** A new message of `admin` decides whether a tenant on the free plan may send it. */
    private fun adminFeatures(root: String): ArchRule =
        classes()
            .that()
            .resideInAPackage("$root.audience.admin..")
            .and()
            .areAssignableTo(Message::class.java)
            .and()
            .areNotInterfaces()
            .should(featureOrListed(root))

    private fun messageOf(handler: JavaClass): Class<*> =
        handler
            .reflect()
            .declaredMethods
            .single { it.name == "handle" && !it.isBridge }
            .parameterTypes
            .single()

    /** Kotlin checks the parameters of a public function before its first line, so those calls do not count. */
    private fun firstCallOf(handler: JavaClass) =
        handler.methodCallsFromSelf
            .filter { it.origin.name == "handle" && JavaModifier.BRIDGE !in it.origin.modifiers }
            .filterNot { it.targetOwner.name == "kotlin.jvm.internal.Intrinsics" }
            .minByOrNull { it.lineNumber }

    private fun workingHoursOrListed(root: String) =
        object : ArchCondition<JavaClass>("check the working hours first exactly for a command in workingHoursCommands") {
            override fun check(
                handler: JavaClass,
                events: ConditionEvents,
            ) {
                val message = messageOf(handler)
                val name = message.name.removePrefix("$root.")
                val calls = handler.methodCallsFromSelf.any { it.name == WORKING_HOURS_CHECK }
                val failure =
                    when {
                        !Command::class.java.isAssignableFrom(message) ->
                            "${handler.name} answers a query, which needs no working hours".takeIf { calls }
                        name in workingHoursCommands ->
                            "${handler.name} must call $WORKING_HOURS_CHECK first".takeUnless {
                                firstCallOf(handler)?.name == WORKING_HOURS_CHECK
                            }
                        calls -> "${handler.name} checks the working hours, but ${message.name} is not in workingHoursCommands"
                        name !in anyHourOperatorCommands ->
                            "${message.name} needs a place in workingHoursCommands or a reason to work at any hour"
                        else -> null
                    }
                failure?.let { events.add(SimpleConditionEvent.violated(handler, it)) }
            }
        }

    /** A new command of `operator` decides whether it waits for the working hours. */
    private fun workingHours(root: String): ArchRule =
        classes()
            .that()
            .resideInAPackage("$root.audience.operator..")
            .and()
            .areAssignableTo(MessageHandler::class.java)
            .and()
            .areNotInterfaces()
            .should(workingHoursOrListed(root))

    private fun isContextType(
        type: JavaClass,
        root: String,
    ) = contexts.any { type.packageName == "$root.$it" || type.packageName.startsWith("$root.$it.") }

    /** Walks into the fields of the audience's own types, because JSON writes them too. */
    private fun contextTypesIn(
        types: Collection<JavaClass>,
        root: String,
    ): Set<JavaClass> {
        val seen = mutableSetOf<JavaClass>()
        val found = mutableSetOf<JavaClass>()
        val pending = ArrayDeque(types)
        while (pending.isNotEmpty()) {
            val type = pending.removeFirst()
            if (!seen.add(type)) continue
            when {
                isContextType(type, root) -> found += type
                type.packageName.startsWith("$root.audience.") ->
                    type.allFields
                        .filterNot { JavaModifier.STATIC in it.modifiers }
                        .forEach { pending += it.type.allInvolvedRawTypes }
            }
        }
        return found
    }

    private fun exposeNoContextTypes(root: String) =
        object : ArchCondition<JavaMethod>("take and return only types of their audience, never those of a context") {
            override fun check(
                method: JavaMethod,
                events: ConditionEvents,
            ) {
                val types = (listOf(method.returnType) + method.parameters.map { it.type }).flatMap { it.allInvolvedRawTypes }
                contextTypesIn(types, root).forEach {
                    events.add(SimpleConditionEvent.violated(method, "${method.fullName} exposes ${it.name}"))
                }
            }
        }

    /** A response belongs to its audience, so two audiences can shape the same data differently. */
    private fun audienceResponses(root: String): ArchRule =
        methods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAPackage("$root.audience..")
            .and()
            .areDeclaredInClassesThat()
            .areMetaAnnotatedWith(CONTROLLER)
            .and()
            .arePublic()
            .should(exposeNoContextTypes(root))

    private fun jooqUsage(root: String): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage("$root.audience..", "$root..domain..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("org.jooq..")

    private fun tableOwner(root: String): ArchRule =
        composite(
            tableOwners.map { (table, owners) ->
                val allowed = owners.map { if (it == "sharedkernel") "$root.$it.." else "$root.$it.adapters.persistence.." }
                noClasses()
                    .that()
                    .resideOutsideOfPackages(*allowed.toTypedArray(), "$root.db..")
                    .should()
                    .dependOnClassesThat()
                    .haveNameMatching("""${Regex.escape(root)}\.$JOOQ_SCHEMAS\.(records\.)?$table(Record)?""")
            },
        )

    private fun tableUnmapped(root: String): ArchRule =
        classes()
            .that()
            .haveNameMatching("""${Regex.escape(root)}\.$JOOQ_SCHEMAS\.[^.]+""")
            .should()
            .haveNameMatching(""".*\.(${tableOwners.keys.joinToString("|")})(\$.*)?""")

    /**
     * These rules check each context, audience or deployable on its own, and a fixture holds a violation in one of them only, so the
     * others find no classes there. Every other rule must check something.
     */
    private fun partsMayBeEmpty(rule: (String) -> ArchRule): (String) -> ArchRule = { root -> rule(root).allowEmptyShould(true) }

    val all: Map<String, (String) -> ArchRule> =
        mapOf(
            "contextapi" to ::contextApi,
            "contextgraph" to partsMayBeEmpty(::contextGraph),
            "sharedkernelindependent" to ::sharedKernelIndependent,
            "domainpurity" to ::domainPurity,
            "awssdk" to ::awsSdk,
            "outgoinghttp" to ::outgoingHttp,
            "callingonlyinworker" to ::callingOnlyInWorker,
            "contextsignoreaudiences" to ::contextsIgnoreAudiences,
            "audienceisolation" to partsMayBeEmpty(::audienceIsolation),
            "deployableaudiences" to partsMayBeEmpty(::deployableAudiences),
            "nocontrollers" to ::noControllersInContexts,
            "workerisolation" to ::workerAndMigratorIsolation,
            "contextmessages" to ::noMessagesInContexts,
            "throttleonlyinapp" to ::throttleOnlyInApp,
            "audiencemessages" to ::audienceMessages,
            "freshauthentication" to ::freshAuthentication,
            "adminfeatures" to ::adminFeatures,
            "workinghours" to ::workingHours,
            "publicmessages" to ::publicMessagesListed,
            "audienceresponses" to ::audienceResponses,
            "jooqusage" to ::jooqUsage,
            "tableowner" to ::tableOwner,
            "tableunmapped" to ::tableUnmapped,
        )
}
