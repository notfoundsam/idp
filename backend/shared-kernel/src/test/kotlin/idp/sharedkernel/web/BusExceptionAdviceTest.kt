package idp.sharedkernel.web

import idp.sharedkernel.security.FeatureRequiredException
import idp.sharedkernel.security.ReauthenticationRequiredException
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.UserLimitReached
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.http.HttpStatus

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
    })
