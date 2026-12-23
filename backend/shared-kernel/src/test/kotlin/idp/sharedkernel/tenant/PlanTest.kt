package idp.sharedkernel.tenant

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.slf4j.LoggerFactory
import java.util.UUID

private fun <T> logged(block: () -> T): Pair<T, List<String>> {
    val logger = LoggerFactory.getLogger(Entitlements::class.java) as Logger
    val appender = ListAppender<ILoggingEvent>().also { it.start() }
    logger.addAppender(appender)
    try {
        return block() to appender.list.map { it.formattedMessage }
    } finally {
        logger.detachAppender(appender)
    }
}

class PlanTest :
    FunSpec({
        test("FREE has no feature and at most 100 users") {
            val free = Entitlements(Plan.FREE)

            Feature.entries.filter { free.has(it) }.shouldBeEmpty()
            free.limit(Limit.MAX_USERS) shouldBe 100
        }

        test("HUB has every feature and unlimited users") {
            val hub = Entitlements(Plan.HUB)

            Feature.entries.filter { hub.has(it) }.shouldContainExactlyInAnyOrder(Feature.entries)
            hub.limit(Limit.MAX_USERS).shouldBeNull()
        }

        test("a chosen subdomain is in HUB, and only a grant gives it on FREE") {
            Entitlements(Plan.HUB).has(Feature.CUSTOM_SUBDOMAIN) shouldBe true
            Entitlements(Plan.FREE).has(Feature.CUSTOM_SUBDOMAIN) shouldBe false
            Entitlements(Plan.FREE, grants = setOf(Feature.CUSTOM_SUBDOMAIN)).has(Feature.CUSTOM_SUBDOMAIN) shouldBe true
        }

        test("a grant on FREE adds that feature alone") {
            val free = Entitlements(Plan.FREE, grants = setOf(Feature.GROUPS))

            Feature.entries.filter { free.has(it) }.shouldContainExactlyInAnyOrder(Feature.GROUPS)
            free.limit(Limit.MAX_USERS) shouldBe 100
        }

        test("an override raises the limit of FREE") {
            Entitlements(Plan.FREE, overrides = mapOf(Limit.MAX_USERS to 500)).limit(Limit.MAX_USERS) shouldBe 500
        }

        test("an override lowers the limit of FREE") {
            Entitlements(Plan.FREE, overrides = mapOf(Limit.MAX_USERS to 10)).limit(Limit.MAX_USERS) shouldBe 10
        }

        test("an override limits HUB, which is unlimited by itself") {
            Entitlements(Plan.HUB, overrides = mapOf(Limit.MAX_USERS to 1_000)).limit(Limit.MAX_USERS) shouldBe 1_000
        }

        test("an override to zero holds") {
            Entitlements(Plan.FREE, overrides = mapOf(Limit.MAX_USERS to 0)).limit(Limit.MAX_USERS) shouldBe 0
        }

        test("stored names become the entitlements") {
            Entitlements.stored(UUID.randomUUID(), "FREE", listOf("GROUPS"), mapOf("MAX_USERS" to 250L)) shouldBe
                Entitlements(Plan.FREE, setOf(Feature.GROUPS), mapOf(Limit.MAX_USERS to 250L))
        }

        test("an unknown feature and limit in the database are ignored and logged") {
            val tenant = UUID.randomUUID()

            val (entitlements, messages) =
                logged {
                    Entitlements.stored(tenant, "HUB", listOf("GROUPS", "TELEPATHY"), mapOf("MAX_USERS" to 5L, "MAX_PLANETS" to 9L))
                }

            entitlements shouldBe Entitlements(Plan.HUB, setOf(Feature.GROUPS), mapOf(Limit.MAX_USERS to 5L))
            messages.shouldContainExactlyInAnyOrder(
                "Tenant $tenant has an unknown feature 'TELEPATHY', ignored",
                "Tenant $tenant has an unknown limit 'MAX_PLANETS', ignored",
            )
        }

        test("an unknown plan in the database falls back to FREE and is logged") {
            val tenant = UUID.randomUUID()

            val (entitlements, messages) = logged { Entitlements.stored(tenant, "ENTERPRISE", emptyList(), emptyMap()) }

            entitlements shouldBe Entitlements(Plan.FREE)
            messages.shouldContainExactlyInAnyOrder("Tenant $tenant has an unknown plan 'ENTERPRISE', ignored")
        }

        test("the default is FREE") {
            Entitlements.DEFAULT shouldBe Entitlements(Plan.FREE)
        }

        test("features and limits list everything the tenant has, a limit null when unlimited") {
            val granted = Entitlements(Plan.FREE, setOf(Feature.GROUPS, Feature.CUSTOM_APPS), mapOf(Limit.MAX_USERS to 5))

            granted.features shouldBe listOf(Feature.CUSTOM_APPS, Feature.GROUPS)
            granted.limits shouldBe mapOf(Limit.MAX_USERS to 5L)
            Entitlements(Plan.HUB).features shouldBe Feature.entries
            Entitlements(Plan.HUB).limits shouldBe mapOf(Limit.MAX_USERS to null)
        }
    })
