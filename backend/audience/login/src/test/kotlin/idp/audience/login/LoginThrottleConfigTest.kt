package idp.audience.login

import idp.audience.login.application.command.BeginDevicePasskey
import idp.audience.login.application.command.BeginPasskeyLogin
import idp.audience.login.application.command.FinishDevicePasskey
import idp.audience.login.application.command.StartFlow
import idp.audience.login.application.command.SubmitLogin
import idp.audience.login.application.command.SubmitPasskey
import idp.audience.login.application.command.SubmitPassword
import idp.audience.login.application.command.SubmitTotp
import idp.audience.login.application.command.recovery.AcceptInvitation
import idp.audience.login.application.command.recovery.ConfirmEmailChange
import idp.audience.login.application.command.recovery.ConfirmPasswordReset
import idp.audience.login.application.command.recovery.RequestEmailChange
import idp.audience.login.application.command.recovery.RequestPasswordReset
import idp.audience.login.application.query.GetRefusedLogin
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.throttle.TenantSize
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleSteps
import idp.sharedkernel.throttle.UnknownBudget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.shouldBe
import java.time.Duration

private const val ADDRESSES_A_TENANT_OUTLASTS = 100L
private const val MAILS_AN_HOUR = 5L
private const val SMALL_TENANT = 30L
private const val LARGE_TENANT = 50_000L

class LoginThrottleConfigTest :
    FunSpec({
        test("every message with a limit checks the device or the address first, so a blocked one spends nothing of its tenant") {
            LoginThrottleConfig.rules.values.forEach { rules ->
                rules.map { it.dimension }.shouldContainExactly(
                    ThrottleDimension.DEVICE_OR_IP,
                    ThrottleDimension.TENANT,
                    ThrottleDimension.TENANT,
                )
                rules.map { it.budget?.devices }.shouldContainExactly(null, ThrottleBudget.KNOWN, ThrottleBudget.UNKNOWN)
            }
        }

        test("a tenant outlasts a botnet: the buckets of its devices start far above the limit of an address") {
            LoginThrottleConfig.rules.values.forEach { rules ->
                val (address, known, unknown) = rules
                known.limit shouldBe unknown.limit
                known.limit.period shouldBe address.limit.period
                known.limit.capacity shouldBeGreaterThanOrEqual address.limit.capacity * ADDRESSES_A_TENANT_OUTLASTS
            }
        }

        test("known devices keep the numbers from before the budgets, and each kind of step has its own") {
            val expected =
                mapOf(
                    StartFlow::class to Triple(ThrottleSteps.NAVIGATION, 30L, 6_000L),
                    SubmitLogin::class to Triple(ThrottleSteps.NAVIGATION, 30L, 6_000L),
                    BeginPasskeyLogin::class to Triple(ThrottleSteps.NAVIGATION, 30L, 6_000L),
                    SubmitPassword::class to Triple(ThrottleSteps.CREDENTIAL, 10L, 1_000L),
                    SubmitPasskey::class to Triple(ThrottleSteps.CREDENTIAL, 10L, 1_000L),
                    ConfirmPasswordReset::class to Triple(ThrottleSteps.CREDENTIAL, 10L, 1_000L),
                    RequestPasswordReset::class to Triple(ThrottleSteps.MAIL, 5L, 500L),
                )

            expected.forEach { (message, numbers) ->
                val (steps, perAddress, perTenant) = numbers
                val (address, known, unknown) = LoginThrottleConfig.rules.getValue(message)
                address.limit.capacity shouldBe perAddress
                known.limit.capacity shouldBe perTenant
                listOf(known.budget?.steps, unknown.budget?.steps).shouldContainExactly(steps, steps)
            }
        }

        test("unknown devices of a small tenant get the floor, of a tenant of 10,000 users or more all of it") {
            val (_, _, credential) = LoginThrottleConfig.rules.getValue(SubmitPassword::class)
            val (_, _, navigation) = LoginThrottleConfig.rules.getValue(StartFlow::class)
            val (_, _, mail) = LoginThrottleConfig.rules.getValue(RequestPasswordReset::class)

            UnknownBudget.scale(navigation.limit, TenantSize(SMALL_TENANT)).capacity shouldBe 120
            UnknownBudget.scale(credential.limit, TenantSize(SMALL_TENANT)).capacity shouldBe 20
            UnknownBudget.scale(mail.limit, TenantSize(SMALL_TENANT)).capacity shouldBe 10
            UnknownBudget.scale(credential.limit, TenantSize(LARGE_TENANT)).capacity shouldBe 1_000
        }

        test("guessing is slower than walking through the steps") {
            val guessing =
                LoginThrottleConfig.rules
                    .getValue(SubmitPassword::class)
                    .first()
                    .limit.capacity
            val walking =
                LoginThrottleConfig.rules
                    .getValue(StartFlow::class)
                    .first()
                    .limit.capacity

            (guessing < walking) shouldBe true
        }

        test("each way to guess a credential is limited") {
            LoginThrottleConfig.rules shouldContainKey SubmitPassword::class
            LoginThrottleConfig.rules shouldContainKey SubmitTotp::class
        }

        test("each way to guess a token of a mail is limited like a credential") {
            val credential = LoginThrottleConfig.rules.getValue(SubmitPassword::class)

            LoginThrottleConfig.rules.getValue(AcceptInvitation::class) shouldBe credential
            LoginThrottleConfig.rules.getValue(ConfirmPasswordReset::class) shouldBe credential
            LoginThrottleConfig.rules.getValue(ConfirmEmailChange::class) shouldBe credential
        }

        test("a code for a new device is limited like a credential at both of its steps") {
            val credential = LoginThrottleConfig.rules.getValue(SubmitPassword::class)

            LoginThrottleConfig.rules.getValue(BeginDevicePasskey::class) shouldBe credential
            LoginThrottleConfig.rules.getValue(FinishDevicePasskey::class) shouldBe credential
        }

        test("what sends a mail is far slower than guessing: a person needs one or two") {
            listOf(RequestPasswordReset::class, RequestEmailChange::class).forEach { message ->
                val (address, _) = LoginThrottleConfig.rules.getValue(message)

                address.limit.period shouldBe Duration.ofHours(1)
                address.limit.capacity shouldBe MAILS_AN_HOUR
            }
        }

        test("what is limited has an entry in the security config, so nothing is limited by accident") {
            LoginSecurityConfig.permissions.keys.containsAll(LoginThrottleConfig.rules.keys) shouldBe true
        }

        test("only asking to change the email and reading a refused login are not public, and every role of a user may do both") {
            val guarded = LoginSecurityConfig.permissions.filterValues { it != null }
            guarded.keys shouldBe setOf(RequestEmailChange::class, GetRefusedLogin::class)
            UserRole.entries.forEach { role ->
                LoginSecurityConfig.roles.getValue(Role(role.name)) shouldBe guarded.values.toSet()
            }
        }
    })
