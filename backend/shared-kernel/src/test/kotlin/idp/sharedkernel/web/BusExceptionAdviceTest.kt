package idp.sharedkernel.web

import idp.sharedkernel.security.FeatureRequiredException
import idp.sharedkernel.security.ReauthenticationRequiredException
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.UserLimitReached
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.jooq.exception.DataAccessException
import org.springframework.dao.CannotAcquireLockException
import org.springframework.http.HttpStatus
import java.sql.SQLException

class BusExceptionAdviceTest :
    FunSpec({
        val advice = BusExceptionAdvice()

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

        test("a transaction Postgres rolled back for a deadlock or a serialization failure is 409, so the client tries again") {
            val deadlock = DataAccessException("deadlock", SQLException("deadlock detected", "40P01"))
            val serialization = CannotAcquireLockException("serialization", SQLException("could not serialize", "40001"))

            advice.rolledBack(deadlock).statusCode shouldBe HttpStatus.CONFLICT
            advice.rolledBack(serialization).statusCode shouldBe HttpStatus.CONFLICT
        }

        test("any other failure of the database goes on unchanged") {
            val failure = DataAccessException("denied", SQLException("permission denied", "42501"))

            shouldThrow<DataAccessException> { advice.rolledBack(failure) } shouldBeSameInstanceAs failure
            val bare = DataAccessException("no state")
            shouldThrow<DataAccessException> { advice.rolledBack(bare) } shouldBeSameInstanceAs bare
        }
    })
