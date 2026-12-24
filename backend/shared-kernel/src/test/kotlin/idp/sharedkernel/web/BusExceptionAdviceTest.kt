package idp.sharedkernel.web

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import idp.sharedkernel.security.FeatureRequiredException
import idp.sharedkernel.security.ReauthenticationRequiredException
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.UserLimitReached
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.TooManyRequestsException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.jooq.exception.DataAccessException
import org.slf4j.LoggerFactory
import org.springframework.dao.CannotAcquireLockException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import java.sql.SQLException
import java.time.Duration

private const val DETAIL = "alice@example.test"

class BusExceptionAdviceTest :
    FunSpec({
        val advice = BusExceptionAdvice()

        test("a refusal by a limit is 429 with the wait rounded up, and without a body") {
            val response = advice.tooManyRequests(TooManyRequestsException(Duration.ofMillis(1_200)))

            response.statusCode shouldBe HttpStatus.TOO_MANY_REQUESTS
            response.headers.getFirst(HttpHeaders.RETRY_AFTER) shouldBe "2"
            response.body.shouldBeNull()
        }

        test("a refusal by the budget of unknown devices says so in the body, and an instant wait still asks for a second") {
            val response = advice.tooManyRequests(TooManyRequestsException(Duration.ZERO, ThrottleBudget.UNKNOWN))

            response.statusCode shouldBe HttpStatus.TOO_MANY_REQUESTS
            response.headers.getFirst(HttpHeaders.RETRY_AFTER) shouldBe "1"
            response.body shouldBe mapOf("error" to "new_device_limited")
        }

        test("a refusal by the budget of known devices has no body, since a known device has no other to use") {
            val response = advice.tooManyRequests(TooManyRequestsException(Duration.ofSeconds(3), ThrottleBudget.KNOWN))

            response.statusCode shouldBe HttpStatus.TOO_MANY_REQUESTS
            response.body.shouldBeNull()
        }

        test("a missing feature is 403 and names the feature") {
            val response = advice.featureRequired(FeatureRequiredException(Feature.CUSTOM_APPS))

            response.statusCode shouldBe HttpStatus.FORBIDDEN
            response.body shouldBe mapOf("error" to "feature_required", "feature" to "CUSTOM_APPS")
        }

        test("a full tenant is 409 with an error of its own") {
            val response = advice.userLimitReached(UserLimitReached())

            response.statusCode shouldBe HttpStatus.CONFLICT
            response.body shouldBe mapOf("error" to "user_limit_reached")
        }

        test("a stale login is a 403 of its own") {
            val response = advice.reauthenticationRequired(ReauthenticationRequiredException())

            response.statusCode shouldBe HttpStatus.FORBIDDEN
            response.body shouldBe mapOf("error" to "reauthentication_required")
        }

        test("a transaction Postgres rolled back for a deadlock or a serialization failure is 409, logged with its state alone") {
            val deadlock = DataAccessException("deadlock", SQLException("deadlock of $DETAIL", "40P01"))
            val serialization = CannotAcquireLockException("serialization", SQLException("could not serialize $DETAIL", "40001"))
            val logger = LoggerFactory.getLogger(BusExceptionAdvice::class.java) as Logger
            val appender = ListAppender<ILoggingEvent>().also { it.start() }
            logger.addAppender(appender)

            try {
                advice.rolledBack(deadlock).statusCode shouldBe HttpStatus.CONFLICT
                advice.rolledBack(serialization).statusCode shouldBe HttpStatus.CONFLICT
            } finally {
                logger.detachAppender(appender)
            }

            appender.list.map { it.level } shouldBe List(2) { Level.WARN }
            appender.list.map { it.formattedMessage } shouldBe
                listOf("event=transaction_rolled_back state=40P01", "event=transaction_rolled_back state=40001")
            appender.list.forEach { it.throwableProxy shouldBe null }
        }

        test("any other failure of the database goes on unchanged") {
            val failure = DataAccessException("denied", SQLException("permission denied", "42501"))

            shouldThrow<DataAccessException> { advice.rolledBack(failure) } shouldBeSameInstanceAs failure
            val bare = DataAccessException("no state")
            shouldThrow<DataAccessException> { advice.rolledBack(bare) } shouldBeSameInstanceAs bare
        }
    })
