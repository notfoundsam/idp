package idp.operators.application

import com.webauthn4j.data.AttestationConveyancePreference
import com.webauthn4j.data.AuthenticatorSelectionCriteria
import com.webauthn4j.data.PublicKeyCredentialCreationOptions
import com.webauthn4j.data.PublicKeyCredentialParameters
import com.webauthn4j.data.PublicKeyCredentialRequestOptions
import com.webauthn4j.data.PublicKeyCredentialRpEntity
import com.webauthn4j.data.PublicKeyCredentialType
import com.webauthn4j.data.PublicKeyCredentialUserEntity
import com.webauthn4j.data.ResidentKeyRequirement
import com.webauthn4j.data.UserVerificationRequirement
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier
import com.webauthn4j.data.client.Origin
import com.webauthn4j.data.client.challenge.DefaultChallenge
import com.webauthn4j.test.authenticator.webauthn.NoneAttestationAuthenticator
import com.webauthn4j.test.authenticator.webauthn.WebAuthnAuthenticatorAdaptor
import com.webauthn4j.test.client.ClientPlatform
import idp.operators.adapters.persistence.Operators
import idp.operators.domain.AddedVia
import idp.operators.domain.InvalidOperator
import idp.operators.domain.Operator
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.testing.LOCK_WAIT_SECONDS
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.awaitLockWaits
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import org.jooq.exception.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

private const val HOST = "ops.idp.test"
private const val OTHER_HOST = "acme.idp.test"
private const val IP = "198.51.100.7"
private const val AHEAD_OF_ANY_AUTHENTICATOR = 1_000_000L
private const val BREAK_GLASS_AUTHOR = "arn:aws:iam::123456789012:user/ada"
private val INVITATION: Duration = Duration.ofHours(72)

private class RecordingAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()
    val denials = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) {
        denials += record
    }
}

private fun https(host: String) = Origin("https://$host")

private fun sha256(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())

private fun ByteArray.tampered(): ByteArray = copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }

/** The browser and a platform authenticator of one operator. A synced passkey keeps no counter: [countsUp] false, it always sends 0. */
private class Device(
    countsUp: Boolean = true,
) {
    private val client =
        ClientPlatform(https(HOST), WebAuthnAuthenticatorAdaptor(NoneAttestationAuthenticator().apply { isCountUpEnabled = countsUp }))

    fun attestation(
        options: OperatorRegistrationOptions,
        origin: Origin = https(HOST),
    ): OperatorAttestation {
        client.origin = origin
        val credential =
            client.create(
                PublicKeyCredentialCreationOptions(
                    PublicKeyCredentialRpEntity(HOST, "ops"),
                    PublicKeyCredentialUserEntity(options.userHandle, options.name, options.displayName),
                    DefaultChallenge(options.challenge),
                    options.algorithms.map {
                        PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.create(it))
                    },
                    null,
                    null,
                    AuthenticatorSelectionCriteria(null, ResidentKeyRequirement.REQUIRED, UserVerificationRequirement.REQUIRED),
                    AttestationConveyancePreference.NONE,
                    null,
                ),
            )
        val response = credential.response.shouldNotBeNull()
        return OperatorAttestation(response.attestationObject.shouldNotBeNull(), response.clientDataJSON.shouldNotBeNull())
    }

    fun assertion(
        challenge: ByteArray,
        origin: Origin = https(HOST),
    ): OperatorAssertion {
        client.origin = origin
        val required = UserVerificationRequirement.REQUIRED
        val credential = client.get(PublicKeyCredentialRequestOptions(DefaultChallenge(challenge), null, HOST, null, required, null))
        val response = credential.response.shouldNotBeNull()
        return OperatorAssertion(
            credential.rawId.shouldNotBeNull(),
            response.userHandle,
            response.authenticatorData.shouldNotBeNull(),
            response.clientDataJSON.shouldNotBeNull(),
            response.signature.shouldNotBeNull(),
        )
    }
}

private class Accounts {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val audit = RecordingAudit()
    val clock = MovableClock()
    val opsTransaction = PlatformTransaction(database.pooled("ops_runtime"))
    val workerTransaction = PlatformTransaction(database.pooled("worker_runtime"))
    val ops = OperatorsService(opsTransaction, audit, clock)
    val worker = OperatorsService(workerTransaction, audit, clock)

    fun invite(
        email: String = "ada@ops.test",
        displayName: String = "Ada Lovelace",
    ): UUID {
        val now = clock.instant()
        val operator = Operator.invited(displayName, email, BREAK_GLASS_AUTHOR, AddedVia.BREAK_GLASS, now, now.plus(INVITATION))
        opsTransaction.execute { dsl -> Operators().add(dsl, operator) }
        return operator.id
    }

    fun token(operatorId: UUID): String = worker.issueEnrolment(operatorId).shouldNotBeNull().token

    fun enrol(
        token: String,
        device: Device,
        label: String? = null,
    ): UUID {
        val options = ops.enrolmentOptions(token)
        return ops.enrol(token, device.attestation(options), options.challenge, HOST, label, IP)
    }

    /** An active operator with one passkey on [device]. */
    fun enrolled(
        device: Device,
        email: String = "ada@ops.test",
        displayName: String = "Ada Lovelace",
    ): UUID = invite(email, displayName).also { enrol(token(it), device) }

    fun login(
        device: Device,
        origin: Origin = https(HOST),
    ): LoggedInOperator {
        val challenge = ops.loginOptions()
        return ops.login(device.assertion(challenge, origin), challenge, HOST, IP)
    }

    fun addPasskey(
        operatorId: UUID,
        device: Device,
        label: String? = null,
    ): UUID {
        val options = ops.passkeyOptions(operatorId)
        return ops.addPasskey(operatorId, device.attestation(options), options.challenge, HOST, label, IP)
    }

    fun status(operatorId: UUID): String =
        sql.queryForObject("SELECT status FROM platform.operators WHERE id = ?", String::class.java, operatorId)!!

    fun enrolments(operatorId: UUID): Int =
        sql.queryForObject("SELECT count(*) FROM platform.operator_enrolments WHERE operator_id = ?", Int::class.java, operatorId)!!

    fun passkeyCount(operatorId: UUID): Int =
        sql.queryForObject("SELECT count(*) FROM platform.operator_passkeys WHERE operator_id = ?", Int::class.java, operatorId)!!

    fun sessionsValidAfter(operatorId: UUID): Instant =
        sql
            .queryForObject("SELECT sessions_valid_after FROM platform.operators WHERE id = ?", Timestamp::class.java, operatorId)!!
            .toInstant()

    fun remove(operatorId: UUID) {
        sql.update("UPDATE platform.operators SET status = 'REMOVED', approver = false, approver_since = NULL WHERE id = ?", operatorId)
    }

    fun changes(action: String) = audit.changes.filter { it.action == action }
}

class OperatorsServiceTest :
    FunSpec({
        test("ops is a host of its own below the base domain") {
            OpsHost.of("idp.example") shouldBe "ops.idp.example"
        }

        context("listing operators") {
            test("shows every operator with its address and status, removed ones too, the oldest first") {
                Accounts().run {
                    val active = enrolled(Device())
                    clock.offset = clock.offset.plusSeconds(1)
                    val invited = invite("grace@ops.test", "Grace Hopper")
                    clock.offset = clock.offset.plusSeconds(1)
                    val removed = invite("alan@ops.test", "Alan Turing")
                    remove(removed)

                    val listed = worker.operators()

                    listed.map { it.id } shouldContainExactly listOf(active, invited, removed)
                    listed.map { it.status } shouldContainExactly
                        listOf("ACTIVE", "INVITED", "REMOVED")
                    listed[1].email shouldBe "grace@ops.test"
                    listed[1].displayName shouldBe "Grace Hopper"
                    listed[1].addedVia shouldBe "BREAK_GLASS"
                    listed[1].invitedUntil shouldBe
                        sql
                            .queryForObject("SELECT invited_until FROM platform.operators WHERE id = ?", Timestamp::class.java, invited)!!
                            .toInstant()
                    listed[0].invitedUntil.shouldBeNull()
                }
            }

            test("is empty before the first operator") {
                Accounts().run { ops.operators().shouldBeEmpty() }
            }
        }

        context("issuing an enrolment") {
            test("stores only the hash of a 256-bit token, expiring with the invitation, and returns the address") {
                Accounts().run {
                    val id = invite(email = "Ada@Ops.test")

                    val issued = worker.issueEnrolment(id).shouldNotBeNull()

                    issued.email shouldBe "ada@ops.test"
                    issued.token shouldMatch Regex("[A-Za-z0-9_-]{43}")
                    issued.toString() shouldBe "IssuedEnrolment(***)"
                    val stored =
                        sql.queryForMap("SELECT token_hash, expires_at FROM platform.operator_enrolments WHERE operator_id = ?", id)
                    (stored["token_hash"] as ByteArray).toList() shouldBe sha256(issued.token).toList()
                    val invitedUntil =
                        sql.queryForObject("SELECT invited_until FROM platform.operators WHERE id = ?", Timestamp::class.java, id)
                    stored["expires_at"] shouldBe invitedUntil
                }
            }

            test("issues another token on each call while the invitation runs") {
                Accounts().run {
                    val id = invite()

                    (token(id) == token(id)) shouldBe false
                    enrolments(id) shouldBe 2
                }
            }

            test("issues nothing once the invitation ended") {
                Accounts().run {
                    val id = invite()
                    clock.offset = INVITATION

                    worker.issueEnrolment(id).shouldBeNull()
                    enrolments(id) shouldBe 0
                }
            }

            test("issues nothing to an active, removed or unknown operator") {
                Accounts().run {
                    val active = enrolled(Device())
                    val removed = invite(email = "bob@ops.test", displayName = "Bob").also(::remove)

                    worker.issueEnrolment(active).shouldBeNull()
                    worker.issueEnrolment(removed).shouldBeNull()
                    worker.issueEnrolment(UUID.randomUUID()).shouldBeNull()
                }
            }

            test("rolls back with the transaction of the caller, so a mail that fails leaves no token") {
                Accounts().run {
                    val id = invite()

                    shouldThrow<IllegalStateException> {
                        workerTransaction.execute {
                            worker.issueEnrolment(id).shouldNotBeNull()
                            error("the mail failed")
                        }
                    }

                    enrolments(id) shouldBe 0
                }
            }

            test("is refused to ops, which only spends tokens") {
                Accounts().run {
                    val id = invite()

                    shouldThrow<DataAccessException> { ops.issueEnrolment(id) }.message shouldContain "permission denied"
                }
            }
        }

        context("enrolment options") {
            test("name the operator for the authenticator and exclude nothing") {
                Accounts().run {
                    val id = invite()

                    val options = ops.enrolmentOptions(token(id))

                    options.challenge.size shouldBe 32
                    options.userHandle.toList() shouldBe Operator.userHandle(id).toList()
                    options.name shouldBe "ada@ops.test"
                    options.displayName shouldBe "Ada Lovelace"
                    options.algorithms shouldContainExactly listOf(-7L, -8L, -257L)
                    options.excludeCredentials.shouldBeEmpty()
                }
            }

            test("hand out a new challenge each time") {
                Accounts().run {
                    val token = token(invite())

                    (ops.enrolmentOptions(token).challenge.contentEquals(ops.enrolmentOptions(token).challenge)) shouldBe false
                }
            }

            test("are refused for an unknown, expired or spent token and for an operator no longer invited") {
                Accounts().run {
                    val spent = invite().let(::token).also { enrol(it, Device()) }
                    val removed = invite(email = "bob@ops.test", displayName = "Bob").let { id -> token(id).also { remove(id) } }
                    val expired = token(invite(email = "carol@ops.test", displayName = "Carol"))

                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions("unknown") }
                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(spent) }
                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(removed) }
                    clock.offset = INVITATION
                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(expired) }.message shouldBe "The enrolment link is not valid"
                }
            }
        }

        context("enrolling") {
            test("stores the passkey, activates the operator, spends every token and records the enrolment") {
                Accounts().run {
                    val id = invite()
                    val token = token(id)
                    token(id)

                    enrol(token, Device(), label = " laptop ") shouldBe id

                    status(id) shouldBe "ACTIVE"
                    enrolments(id) shouldBe 0
                    val passkey = ops.passkeysOf(id).single()
                    passkey.label shouldBe "laptop"
                    passkey.lastUsedAt.shouldBeNull()
                    sql
                        .queryForObject(
                            "SELECT invited_until FROM platform.operators WHERE id = ?",
                            Timestamp::class.java,
                            id,
                        ).shouldBeNull()
                    changes("operator.enrolled") shouldContainExactly
                        listOf(
                            AuditRecord(
                                Actor.Operator(id.toString()),
                                "operator.enrolled",
                                AuditTarget.operator(id),
                                IP,
                                mapOf("passkey" to passkey.id.toString()),
                            ),
                        )
                }
            }

            test("ends every session from before it, so none that raced a re-enrolment comes back with the operator") {
                Accounts().run {
                    val id = invite()
                    val token = token(id)
                    val beforeEnrolment = clock.instant().truncatedTo(ChronoUnit.MICROS)
                    clock.offset = Duration.ofSeconds(1)

                    enrol(token, Device())

                    status(id) shouldBe "ACTIVE"
                    ops.sessionValid(id, beforeEnrolment) shouldBe false
                    sessionsValidAfter(id) shouldBeGreaterThan beforeEnrolment
                }
            }

            test("refuses the same token a second time") {
                Accounts().run {
                    val token = token(invite())
                    val options = ops.enrolmentOptions(token)
                    enrol(token, Device())

                    shouldThrow<EnrolmentNotValid> { ops.enrol(token, Device().attestation(options), options.challenge, HOST) }
                }
            }

            test("refuses a second token of the same invitation once a passkey is enrolled") {
                Accounts().run {
                    val id = invite()
                    val first = token(id)
                    val second = token(id)
                    val options = ops.enrolmentOptions(second)
                    enrol(first, Device())

                    shouldThrow<EnrolmentNotValid> { ops.enrol(second, Device().attestation(options), options.challenge, HOST) }

                    passkeyCount(id) shouldBe 1
                }
            }

            test("refuses an expired token") {
                Accounts().run {
                    val id = invite()
                    val token = token(id)
                    val options = ops.enrolmentOptions(token)
                    clock.offset = INVITATION

                    shouldThrow<EnrolmentNotValid> { ops.enrol(token, Device().attestation(options), options.challenge, HOST) }

                    status(id) shouldBe "INVITED"
                }
            }

            test("refuses an unknown token") {
                Accounts().run {
                    val options = ops.enrolmentOptions(token(invite()))

                    shouldThrow<EnrolmentNotValid> { ops.enrol("unknown", Device().attestation(options), options.challenge, HOST) }
                }
            }

            test("refuses an operator removed after the link was mailed") {
                Accounts().run {
                    val id = invite()
                    val token = token(id)
                    val options = ops.enrolmentOptions(token)
                    remove(id)

                    shouldThrow<EnrolmentNotValid> { ops.enrol(token, Device().attestation(options), options.challenge, HOST) }

                    passkeyCount(id) shouldBe 0
                }
            }

            test("refuses a token of an earlier invitation that a re-enrolment left behind, while one of the new invitation enrols") {
                Accounts().run {
                    val id = invite()
                    val earlier = token(id)
                    val options = ops.enrolmentOptions(earlier)
                    sql.update("UPDATE platform.operators SET invited_until = invited_until + interval '1 minute' WHERE id = ?", id)

                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(earlier) }
                    shouldThrow<EnrolmentNotValid> { ops.enrol(earlier, Device().attestation(options), options.challenge, HOST) }

                    status(id) shouldBe "INVITED"
                    enrol(token(id), Device()) shouldBe id
                }
            }

            test("refuses a passkey made for another origin and keeps the token") {
                Accounts().run {
                    val id = invite()
                    val token = token(id)
                    val options = ops.enrolmentOptions(token)

                    shouldThrow<OperatorPasskeyNotValid> {
                        ops.enrol(token, Device().attestation(options, https(OTHER_HOST)), options.challenge, HOST)
                    }

                    status(id) shouldBe "INVITED"
                    enrol(token, Device()) shouldBe id
                }
            }

            test("refuses a response to another challenge") {
                Accounts().run {
                    val token = token(invite())
                    val options = ops.enrolmentOptions(token)

                    shouldThrow<OperatorPasskeyNotValid> {
                        ops.enrol(token, Device().attestation(options), ops.enrolmentOptions(token).challenge, HOST)
                    }
                }
            }

            test("records each refusal with its reason, naming the operator once the link does") {
                Accounts().run {
                    val id = invite()
                    val token = token(id)
                    val options = ops.enrolmentOptions(token)

                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions("unknown", IP) }
                    shouldThrow<EnrolmentNotValid> { ops.enrol("unknown", Device().attestation(options), options.challenge, HOST, ip = IP) }
                    shouldThrow<OperatorPasskeyNotValid> {
                        ops.enrol(token, Device().attestation(options, https(OTHER_HOST)), options.challenge, HOST, ip = IP)
                    }
                    clock.offset = INVITATION
                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(token, IP) }
                    shouldThrow<EnrolmentNotValid> { ops.enrol(token, Device().attestation(options), options.challenge, HOST, ip = IP) }

                    fun refused(
                        target: UUID?,
                        reason: String,
                    ) = AuditRecord(
                        Actor.Anonymous,
                        "operator.enrolment_refused",
                        target?.let(AuditTarget::operator),
                        IP,
                        mapOf(
                            "reason" to reason,
                        ),
                    )
                    audit.denials shouldContainExactly
                        listOf(
                            refused(null, "invalid_link"),
                            refused(null, "invalid_link"),
                            refused(id, "invalid_passkey"),
                            refused(null, "invalid_link"),
                            refused(null, "invalid_link"),
                        )
                    changes("operator.enrolled").shouldBeEmpty()
                }
            }

            test("refuses a passkey another operator already enrolled, and the operator stays invited") {
                Accounts().run {
                    val ada = invite()
                    val bob = invite(email = "bob@ops.test", displayName = "Bob")
                    val adaToken = token(ada)
                    val bobToken = token(bob)
                    val options = ops.enrolmentOptions(adaToken)
                    val attestation = Device().attestation(options)
                    ops.enrol(adaToken, attestation, options.challenge, HOST)

                    shouldThrow<OperatorPasskeyNotValid> { ops.enrol(bobToken, attestation, options.challenge, HOST) }

                    status(bob) shouldBe "INVITED"
                    enrolments(bob) shouldBe 1
                }
            }

            test("refuses a label that is not printable before it spends the token") {
                Accounts().run {
                    val id = invite()
                    val token = token(id)

                    shouldThrow<InvalidOperator> { enrol(token, Device(), label = "\u202E") }

                    enrolments(id) shouldBe 1
                }
            }
        }

        context("logging in") {
            test("returns the operator, updates the passkey and records the login") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    val before = sql.queryForObject("SELECT sign_count FROM platform.operator_passkeys", Long::class.java)!!

                    val operator = login(device)

                    operator.id shouldBe id
                    operator.displayName shouldBe "Ada Lovelace"
                    (operator.authenticatedAt > sessionsValidAfter(id)) shouldBe true
                    val passkey = ops.passkeysOf(id).single()
                    passkey.lastUsedAt shouldBe operator.authenticatedAt
                    (sql.queryForObject("SELECT sign_count FROM platform.operator_passkeys", Long::class.java)!! > before) shouldBe true
                    changes("operator.logged_in") shouldContainExactly
                        listOf(
                            AuditRecord(
                                Actor.Operator(id.toString()),
                                "operator.logged_in",
                                AuditTarget.operator(id),
                                IP,
                                mapOf("passkey" to passkey.id.toString()),
                            ),
                        )
                    audit.denials.shouldBeEmpty()
                }
            }

            test("hands out a new challenge each time") {
                Accounts().run {
                    ops.loginOptions().size shouldBe 32
                    ops.loginOptions().contentEquals(ops.loginOptions()) shouldBe false
                }
            }

            fun Accounts.refusedWith(
                reason: String,
                operatorId: UUID?,
                attempt: () -> Unit,
            ) {
                shouldThrow<OperatorPasskeyNotValid> { attempt() }.message shouldBe "The passkey is not valid"
                val target = operatorId?.let(AuditTarget::operator)
                audit.denials shouldContainExactly
                    listOf(AuditRecord(Actor.Anonymous, "operator.login_refused", target, IP, mapOf("reason" to reason)))
                changes("operator.logged_in").shouldBeEmpty()
            }

            test("refuses a credential nobody enrolled") {
                Accounts().run {
                    val device = Device()
                    enrolled(device)
                    val challenge = ops.loginOptions()
                    val assertion = device.assertion(challenge)
                    val unknown =
                        OperatorAssertion(
                            assertion.credentialId.tampered(),
                            assertion.userHandle,
                            assertion.authenticatorData,
                            assertion.clientDataJson,
                            assertion.signature,
                        )

                    refusedWith("unknown_credential", null) { ops.login(unknown, challenge, HOST, IP) }
                }
            }

            test("refuses a passkey that sends the handle of another operator") {
                Accounts().run {
                    val device = Device()
                    enrolled(device)
                    val challenge = ops.loginOptions()
                    val assertion = device.assertion(challenge)
                    val foreign =
                        OperatorAssertion(
                            assertion.credentialId,
                            Operator.userHandle(UUID.randomUUID()),
                            assertion.authenticatorData,
                            assertion.clientDataJson,
                            assertion.signature,
                        )

                    refusedWith("unknown_credential", null) { ops.login(foreign, challenge, HOST, IP) }
                }
            }

            test("refuses an operator who is no longer active") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    remove(id)

                    refusedWith("not_active", id) { login(device) }
                }
            }

            test("refuses a bad signature") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    val challenge = ops.loginOptions()
                    val assertion = device.assertion(challenge)
                    val forged =
                        OperatorAssertion(
                            assertion.credentialId,
                            assertion.userHandle,
                            assertion.authenticatorData,
                            assertion.clientDataJson,
                            assertion.signature.tampered(),
                        )

                    refusedWith("invalid_assertion", id) { ops.login(forged, challenge, HOST, IP) }
                }
            }

            test("refuses a response from another origin") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)

                    refusedWith("invalid_assertion", id) { login(device, https(OTHER_HOST)) }
                }
            }

            test("refuses a response to another challenge") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    val assertion = device.assertion(ops.loginOptions())

                    refusedWith("invalid_assertion", id) { ops.login(assertion, ops.loginOptions(), HOST, IP) }
                }
            }

            test("refuses a counter behind the stored one and records it as a regression") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    sql.update("UPDATE platform.operator_passkeys SET sign_count = ?", AHEAD_OF_ANY_AUTHENTICATOR)

                    refusedWith("counter_regressed", id) { login(device) }

                    sql.queryForObject("SELECT sign_count FROM platform.operator_passkeys", Long::class.java) shouldBe
                        AHEAD_OF_ANY_AUTHENTICATOR
                }
            }

            test("logs in again and again with a passkey that keeps no counter, as a synced passkey does") {
                Accounts().run {
                    val device = Device(countsUp = false)
                    val id = enrolled(device)

                    login(device).id shouldBe id
                    login(device).id shouldBe id

                    sql.queryForObject("SELECT sign_count FROM platform.operator_passkeys", Long::class.java) shouldBe 0L
                    changes("operator.logged_in").size shouldBe 2
                }
            }

            test("refuses a passkey that sends no counter once it sent one, as a regression") {
                Accounts().run {
                    val device = Device(countsUp = false)
                    val id = enrolled(device)
                    sql.update("UPDATE platform.operator_passkeys SET sign_count = 5")

                    refusedWith("counter_regressed", id) { login(device) }
                }
            }

            test("refuses a replayed response, whose counter no longer grows") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    val challenge = ops.loginOptions()
                    val assertion = device.assertion(challenge)
                    ops.login(assertion, challenge, HOST, IP)
                    audit.changes.clear()

                    refusedWith("counter_regressed", id) { ops.login(assertion, challenge, HOST, IP) }
                }
            }
        }

        context("a session") {
            test("is valid for an active operator from the moment of its login") {
                Accounts().run {
                    val device = Device()
                    enrolled(device)

                    val operator = login(device)

                    ops.sessionValid(operator.id, operator.authenticatedAt) shouldBe true
                }
            }

            test("that started before the sessions of the operator were ended is not valid") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    val ended = sessionsValidAfter(id)

                    ops.sessionValid(id, ended) shouldBe false
                    ops.sessionValid(id, ended.minusSeconds(1)) shouldBe false
                    ops.sessionValid(id, ended.plusMillis(1)) shouldBe true
                }
            }

            test("of a removed, invited or unknown operator is not valid") {
                Accounts().run {
                    val later = clock.instant().plusSeconds(60)
                    val removed = enrolled(Device()).also(::remove)
                    val invited = invite(email = "bob@ops.test", displayName = "Bob")

                    ops.sessionValid(removed, later) shouldBe false
                    ops.sessionValid(invited, later) shouldBe false
                    ops.sessionValid(UUID.randomUUID(), later) shouldBe false
                }
            }
        }

        context("a session held in a transaction") {
            test("is valid as on a request") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    val session = login(device)
                    val ended = sessionsValidAfter(id)
                    val later = clock.instant().plusSeconds(60)
                    val removed = enrolled(Device(), "bob@ops.test", "Bob").also(::remove)
                    val invited = invite(email = "carol@ops.test", displayName = "Carol")

                    opsTransaction.execute { ops.holdSession(id, session.authenticatedAt) } shouldBe true
                    opsTransaction.execute { ops.holdSession(id, ended) } shouldBe false
                    opsTransaction.execute { ops.holdSession(removed, later) } shouldBe false
                    opsTransaction.execute { ops.holdSession(invited, later) } shouldBe false
                    opsTransaction.execute { ops.holdSession(UUID.randomUUID(), later) } shouldBe false
                }
            }

            test("waits for a passkey removal in progress and is no longer valid once that commits") {
                Accounts().run {
                    val laptop = Device()
                    val id = enrolled(laptop)
                    val phone = addPasskey(id, Device())
                    val session = login(laptop)
                    val paused = ClockPausedUntilLockWait(clock, sql)
                    val removing = OperatorsService(opsTransaction, audit, paused)

                    val removal = CompletableFuture.supplyAsync { removing.removePasskey(id, phone) }
                    paused.reached.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
                    val held = opsTransaction.execute { ops.holdSession(id, session.authenticatedAt) }
                    removal.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)

                    paused.waited shouldBe true
                    held shouldBe false
                }
            }
        }

        context("an approver") {
            fun Accounts.makeApprover(
                id: UUID,
                since: Instant,
            ) {
                sql.update("UPDATE platform.operators SET approver = true, approver_since = ? WHERE id = ?", Timestamp.from(since), id)
            }

            test("is an active operator with the flag, held in the caller's transaction") {
                Accounts().run {
                    val approver = enrolled(Device())
                    val other = enrolled(Device(), "bob@ops.test", "Bob")
                    val invited = invite("carol@ops.test", "Carol")
                    makeApprover(approver, sessionsValidAfter(approver))
                    makeApprover(invited, clock.instant())

                    opsTransaction.execute { ops.ensureApprover(approver) }
                    listOf(other, invited, UUID.randomUUID()).forEach { id ->
                        shouldThrow<ApproverRequired> { opsTransaction.execute { ops.ensureApprover(id) } }
                    }
                    val request = AuditTarget.tenantRequest(UUID.randomUUID(), null)
                    shouldThrow<ApproverRequired> { ops.ensureApprover(other, request, IP) }
                    audit.denials.last() shouldBe AuditRecord(Actor.Operator("$other"), "access.approver_required", request, IP)
                    audit.denials.map { it.action }.distinct() shouldContainExactly listOf("access.approver_required")
                    audit.changes.filter { it.action == "access.approver_required" }.shouldBeEmpty()
                    ops.operators().map { it.approver } shouldContainExactly listOf(true, false, true)
                    ops.operators().first().approverSince shouldBe sessionsValidAfter(approver)
                }
            }

            test("counts an approval made after its sessions last ended and after it became an approver") {
                Accounts().run {
                    val id = enrolled(Device())
                    val since = sessionsValidAfter(id).plusSeconds(60)
                    makeApprover(id, since)

                    ops.countsApproval("$id", since.plusMillis(1)) shouldBe true
                    ops.countsApproval("$id".uppercase(), since.plusMillis(1)) shouldBe true
                    ops.countsApproval("$id", since) shouldBe false
                    ops.countsApproval("$id", sessionsValidAfter(id).plusSeconds(1)) shouldBe false
                    ops.countsApproval("${UUID.randomUUID()}", since.plusSeconds(1)) shouldBe false
                    ops.countsApproval("arn:aws:sts::123456789012:assumed-role/idp-cli/1", since.plusSeconds(1)) shouldBe false
                    remove(id)
                    ops.countsApproval("$id", since.plusSeconds(1)) shouldBe false
                }
            }

            test("holds the row of a counted approval until the caller's transaction ends, so nothing voids it before the caller commits") {
                Accounts().run {
                    val id = enrolled(Device())
                    val since = sessionsValidAfter(id).plusSeconds(60)
                    makeApprover(id, since)

                    worker.holdsApproval("$id", since) shouldBe false
                    worker.holdsApproval("${UUID.randomUUID()}", since.plusSeconds(1)) shouldBe false
                    worker.holdsApproval("arn:aws:sts::123456789012:assumed-role/idp-cli/1", since.plusSeconds(1)) shouldBe false
                    val removal =
                        workerTransaction.execute {
                            worker.holdsApproval("$id", since.plusMillis(1)) shouldBe true
                            val removal = CompletableFuture.runAsync { remove(id) }
                            sql.awaitLockWaits { removal.isDone } shouldBe true
                            status(id) shouldBe "ACTIVE"
                            removal
                        }
                    removal.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)

                    worker.holdsApproval("$id", since.plusSeconds(1)) shouldBe false
                }
            }
        }

        context("adding a passkey") {
            test("excludes the passkeys the operator holds") {
                Accounts().run {
                    val device = Device()
                    val id = enrolled(device)
                    val held = device.assertion(ops.loginOptions()).credentialId

                    val options = ops.passkeyOptions(id)

                    options.excludeCredentials.map { it.toList() } shouldContainExactly listOf(held.toList())
                    options.name shouldBe "ada@ops.test"
                }
            }

            test("stores a second passkey that logs in too, and records it") {
                Accounts().run {
                    val id = enrolled(Device())
                    val phone = Device()

                    val passkeyId = addPasskey(id, phone, label = "phone")

                    ops.passkeysOf(id).map { it.label } shouldBe listOf(null, "phone")
                    ops.passkeysOf(id).last().id shouldBe passkeyId
                    login(phone).id shouldBe id
                    changes("operator.passkey_added") shouldContainExactly
                        listOf(
                            AuditRecord(
                                Actor.Operator(id.toString()),
                                "operator.passkey_added",
                                AuditTarget.operator(id),
                                IP,
                                mapOf("passkey" to passkeyId.toString()),
                            ),
                        )
                }
            }

            test("refuses a passkey made for another origin") {
                Accounts().run {
                    val id = enrolled(Device())
                    val options = ops.passkeyOptions(id)

                    shouldThrow<OperatorPasskeyNotValid> {
                        ops.addPasskey(id, Device().attestation(options, https(OTHER_HOST)), options.challenge, HOST)
                    }

                    passkeyCount(id) shouldBe 1
                }
            }

            test("refuses a passkey another operator holds") {
                Accounts().run {
                    val ada = enrolled(Device())
                    val bob = enrolled(Device(), email = "bob@ops.test", displayName = "Bob")
                    val options = ops.passkeyOptions(ada)
                    val attestation = Device().attestation(options)
                    ops.addPasskey(ada, attestation, options.challenge, HOST)

                    shouldThrow<OperatorPasskeyNotValid> { ops.addPasskey(bob, attestation, options.challenge, HOST) }

                    passkeyCount(bob) shouldBe 1
                }
            }

            test("is refused to an operator who is not active") {
                Accounts().run {
                    val invited = invite()
                    val removed = enrolled(Device(), email = "bob@ops.test", displayName = "Bob")
                    val options = ops.passkeyOptions(removed)
                    remove(removed)

                    shouldThrow<OperatorNotFound> { ops.passkeyOptions(invited) }
                    shouldThrow<OperatorNotFound> { ops.passkeyOptions(UUID.randomUUID()) }
                    shouldThrow<OperatorNotFound> { ops.addPasskey(removed, Device().attestation(options), options.challenge, HOST) }
                    passkeyCount(removed) shouldBe 1
                }
            }
        }

        context("removing a passkey") {
            test("deletes it, ends every session of the operator and records it") {
                Accounts().run {
                    val laptop = Device()
                    val id = enrolled(laptop)
                    val phone = Device()
                    val phoneId = addPasskey(id, phone)
                    val session = login(laptop)
                    clock.offset = Duration.ofSeconds(1)

                    val ended = ops.removePasskey(id, phoneId, IP)

                    ended shouldBe sessionsValidAfter(id)
                    ops.passkeysOf(id).map { it.id }.contains(phoneId) shouldBe false
                    passkeyCount(id) shouldBe 1
                    ops.sessionValid(id, session.authenticatedAt) shouldBe false
                    ops.sessionValid(id, ended.plusMillis(1)) shouldBe true
                    changes("operator.passkey_removed") shouldContainExactly
                        listOf(
                            AuditRecord(
                                Actor.Operator(id.toString()),
                                "operator.passkey_removed",
                                AuditTarget.operator(id),
                                IP,
                                mapOf("passkey" to phoneId.toString()),
                            ),
                        )
                    refusedLogin { login(phone) }
                }
            }

            test("refuses the last passkey") {
                Accounts().run {
                    val id = enrolled(Device())
                    val only = ops.passkeysOf(id).single().id

                    shouldThrow<LastOperatorPasskey> { ops.removePasskey(id, only) }

                    passkeyCount(id) shouldBe 1
                    changes("operator.passkey_removed").shouldBeEmpty()
                }
            }

            test("refuses a passkey of another operator or none at all") {
                Accounts().run {
                    val ada = enrolled(Device())
                    addPasskey(ada, Device())
                    val bob = enrolled(Device(), email = "bob@ops.test", displayName = "Bob")
                    val bobs = addPasskey(bob, Device())

                    shouldThrow<OperatorPasskeyNotFound> { ops.removePasskey(ada, bobs) }
                    shouldThrow<OperatorPasskeyNotFound> { ops.removePasskey(ada, UUID.randomUUID()) }

                    passkeyCount(bob) shouldBe 2
                }
            }

            test("is refused to an operator who is not active") {
                Accounts().run {
                    val id = enrolled(Device())
                    val second = addPasskey(id, Device())
                    remove(id)

                    shouldThrow<OperatorNotFound> { ops.removePasskey(id, second) }
                }
            }
        }
    })

private fun refusedLogin(attempt: () -> Unit) {
    shouldThrow<OperatorPasskeyNotValid> { attempt() }
}
