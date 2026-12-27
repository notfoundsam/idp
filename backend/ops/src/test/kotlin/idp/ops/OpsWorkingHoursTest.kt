package idp.ops

import idp.sharedkernel.testing.OpenApiContract
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

private val TOKYO = ZoneId.of("Asia/Tokyo")

/**
 * `ops` open 10:00 to 15:00 in Tokyo, Monday to Friday, so a weekday window starts on Sunday in UTC. Each test takes a week of its
 * own after the coming one and signs its operators in there, since a jump of days ends every session and the clock only moves on.
 */
class OpsWorkingHoursTest :
    FunSpec({
        val contract = OpenApiContract(File("../../contracts/openapi/ops.yaml"))
        val environment = OpsEnvironment()
        val application =
            environment.start(
                "--OPS_WORKING_HOURS_ZONE=Asia/Tokyo",
                "--OPS_WORKING_HOURS_START=10:00",
                "--OPS_WORKING_HOURS_END=15:00",
                "--OPS_WORKING_HOURS_DAYS=MON-FRI",
            )
        val port = application.environment.getProperty("local.server.port")
        val sql = environment.sql

        afterSpec { application.close() }

        fun tokyo(
            week: Long,
            day: DayOfWeek,
            time: String,
        ): Instant =
            LocalDate
                .now(TOKYO)
                .with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                .plusWeeks(week)
                .with(TemporalAdjusters.nextOrSame(day))
                .atTime(LocalTime.parse(time))
                .atZone(TOKYO)
                .toInstant()

        fun OpsResponse.conforms(
            method: String,
            template: String,
        ): OpsResponse {
            contract.statuses(method, template) shouldContain status
            if (status < 300 || body.isNotEmpty()) {
                contract.responseSchema(method, template, status)?.let { contract.shouldMatch(json(), it) }
            }
            return this
        }

        fun OpsResponse.shouldWaitFor(opening: Instant) {
            status shouldBe 409
            json().get("error").asString() shouldBe "outside_working_hours"
            json().get("nextOpening").asString() shouldBe opening.toString()
        }

        fun activeTenant(
            author: OpsClient,
            approver: OpsClient,
        ): UUID =
            author.createTenant(approver).also {
                sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", it)
            }

        fun addition(): String {
            val email = "${UUID.randomUUID()}@$OPERATOR_DOMAIN"
            return """{"kind":"ADD","displayName":"New $email","email":"$email"}"""
        }

        fun counts() =
            listOf(
                "tenant_requests",
                "tenant_request_approvals",
                "operator_changes",
                "operator_change_approvals",
                "catalog_changes",
                "catalog_change_approvals",
            ).map {
                sql.queryForObject("SELECT count(*) FROM platform.$it", Int::class.java)
            }

        test("inside the window an operator submits and another approves, and the session says it is open") {
            environment.moveTo(tokyo(0, DayOfWeek.MONDAY, "11:00"))
            val author = environment.signedIn(port)
            val approver = environment.signedIn(port)

            val session =
                author
                    .get("/api/session")
                    .conforms("GET", "/api/session")
                    .json()
                    .get("workingHours")
            session.get("zone").asString() shouldBe "Asia/Tokyo"
            session.get("start").asString() shouldBe "10:00"
            session.get("end").asString() shouldBe "15:00"
            session.get("days").values().map { it.asString() } shouldBe listOf("MON", "TUE", "WED", "THU", "FRI")
            session.get("openNow").asBoolean() shouldBe true
            session.get("nextOpening").isNull shouldBe true
            val tenant = activeTenant(author, approver)
            approver.approve(author.submit())
            val change = author.post(CHANGE_PATH, addition()).conforms("POST", CHANGE_PATH)
            change.status shouldBe 201
            approver.post("$CHANGE_PATH/${change.json().get("id").asString()}/approve").status shouldBe 204
            author.post("/api/tenants/$tenant/requests/entitlements", """{"plan":"HUB"}""").status shouldBe 201
        }

        test("the start opens the window") {
            val start = tokyo(1, DayOfWeek.TUESDAY, "10:00")
            environment.moveTo(start.minusSeconds(60))
            val author = environment.signedIn(port)
            author.post("/api/requests/tenants", """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE"}""").shouldWaitFor(start)

            environment.moveTo(start)

            author.submit()
        }

        test("outside the window every submission and approval answers 409 with the next opening and changes nothing") {
            environment.moveTo(tokyo(2, DayOfWeek.MONDAY, "11:00"))
            val author = environment.signedIn(port)
            val approver = environment.signedIn(port)
            val tenant = activeTenant(author, approver)
            val request = author.submit()
            val change =
                UUID.fromString(
                    author
                        .post(CHANGE_PATH, addition())
                        .json()
                        .get("id")
                        .asString(),
                )
            val product =
                author
                    .post("/api/catalog-changes", catalogRegistration("Wiki"))
                    .json()
                    .get("id")
                    .asString()
            environment.moveTo(tokyo(2, DayOfWeek.MONDAY, "16:00"))
            val before = counts()
            sql.update("DELETE FROM platform.operator_audit")
            val opening = tokyo(2, DayOfWeek.TUESDAY, "10:00")

            mapOf(
                "/api/requests/tenants" to
                    { author.post("/api/requests/tenants", """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE"}""") },
                "/api/tenants/{id}/requests/entitlements" to {
                    author.post("/api/tenants/$tenant/requests/entitlements", """{"plan":"HUB"}""")
                },
                "/api/tenants/{id}/requests/admin-reinvite" to {
                    author.post("/api/tenants/$tenant/requests/admin-reinvite", """{"contact":"$CONTACT"}""")
                },
                "/api/requests/{id}/approve" to { approver.post("/api/requests/$request/approve") },
                CHANGE_PATH to { author.post(CHANGE_PATH, addition()) },
                "$CHANGE_PATH/{id}/approve" to { approver.post("$CHANGE_PATH/$change/approve") },
                "/api/catalog-changes" to { author.post("/api/catalog-changes", catalogRegistration("Other")) },
                "/api/catalog-changes/{id}/approve" to { approver.post("/api/catalog-changes/$product/approve") },
            ).forEach { (template, call) ->
                call().conforms("POST", template).shouldWaitFor(opening)
            }

            counts() shouldBe before
            environment.audit().shouldBeEmpty()
        }

        test("the check comes first, so even an unknown request or change answers 409") {
            environment.moveTo(tokyo(3, DayOfWeek.WEDNESDAY, "09:00"))
            val approver = environment.signedIn(port)
            val opening = tokyo(3, DayOfWeek.WEDNESDAY, "10:00")

            approver.post("/api/requests/${UUID.randomUUID()}/approve").shouldWaitFor(opening)
            approver.post("$CHANGE_PATH/${UUID.randomUUID()}/approve").shouldWaitFor(opening)
            approver.post("/api/tenants/${UUID.randomUUID()}/requests/entitlements", """{"plan":"HUB"}""").shouldWaitFor(opening)
            approver
                .post(CHANGE_PATH, """{"kind":"REMOVE","operatorId":"${UUID.randomUUID()}"}""")
                .shouldWaitFor(opening)
        }

        test("the end closes the window") {
            environment.moveTo(tokyo(4, DayOfWeek.THURSDAY, "14:00"))
            val author = environment.signedIn(port)
            val approver = environment.signedIn(port)
            val request = author.submit()

            environment.moveTo(tokyo(4, DayOfWeek.THURSDAY, "15:00"))

            approver.post("/api/requests/$request/approve").shouldWaitFor(tokyo(4, DayOfWeek.FRIDAY, "10:00"))
        }

        test("on Friday after the end and over the weekend the window opens next on Monday, and the session says so") {
            val monday = tokyo(6, DayOfWeek.MONDAY, "10:00")
            listOf(tokyo(5, DayOfWeek.FRIDAY, "15:30"), tokyo(5, DayOfWeek.SATURDAY, "12:00"), tokyo(5, DayOfWeek.SUNDAY, "23:00"))
                .forEach { closed ->
                    environment.moveTo(closed)
                    val author = environment.signedIn(port)

                    author.post(CHANGE_PATH, addition()).shouldWaitFor(monday)
                    author.get("/api/session").conforms("GET", "/api/session").json().get("workingHours").run {
                        get("openNow").asBoolean() shouldBe false
                        get("nextOpening").asString() shouldBe monday.toString()
                    }
                }
        }

        test("rejecting, cancelling, vetoing, suspending, passkeys and logging in work outside the window") {
            environment.moveTo(tokyo(7, DayOfWeek.MONDAY, "11:00"))
            val author = environment.signedIn(port)
            val approver = environment.signedIn(port)
            val tenant = activeTenant(author, approver)
            val request = author.submit()
            val other = author.submit()
            val change =
                UUID.fromString(
                    author
                        .post(CHANGE_PATH, addition())
                        .json()
                        .get("id")
                        .asString(),
                )
            val own =
                UUID.fromString(
                    author
                        .post(CHANGE_PATH, addition())
                        .json()
                        .get("id")
                        .asString(),
                )
            val scheduled =
                author
                    .post(CHANGE_PATH, addition())
                    .json()
                    .get("id")
                    .asString()
            approver.post("$CHANGE_PATH/$scheduled/approve").status shouldBe 204
            val reinvite =
                author
                    .post("/api/tenants/$tenant/requests/admin-reinvite", """{"contact":"$CONTACT"}""")
                    .json()
                    .get("id")
                    .asString()
            approver.post("/api/requests/$reinvite/approve").status shouldBe 204
            environment.moveTo(tokyo(7, DayOfWeek.MONDAY, "15:30"))
            author.login().status shouldBe 200
            val late = environment.signedIn(port)

            author.post("/api/requests/$request/cancel").status shouldBe 204
            late.post("/api/requests/$other/reject", """{"reason":"no"}""").status shouldBe 204
            late.post("$CHANGE_PATH/$change/reject", """{"reason":"no"}""").status shouldBe 204
            author.post("$CHANGE_PATH/$own/cancel").status shouldBe 204
            late
                .post(
                    "$CHANGE_PATH/$scheduled/veto",
                    """{"reason":"not after hours"}""",
                ).conforms("POST", "$CHANGE_PATH/{id}/veto")
                .status shouldBe
                204
            late
                .post("/api/requests/$reinvite/veto", """{"reason":"not after hours"}""")
                .conforms("POST", "/api/requests/{id}/veto")
                .status shouldBe 204
            late.post("/api/tenants/$tenant/suspend").status shouldBe 204
            late.post("/api/me/passkeys/options").status shouldBe 200
            late.get("/api/requests").status shouldBe 200
        }
    })

private const val CHANGE_PATH = "/api/operator-changes"
