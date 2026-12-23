package idp.ops.security

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private val LOGGED_IN = Instant.parse("2026-12-23T10:00:00Z")
private val ENDED = LOGGED_IN.plusSeconds(60)

/** As Tomcat, which has no session to move once another request of it invalidated the session. */
private class ServletRequest : MockHttpServletRequest() {
    override fun changeSessionId(): String {
        checkNotNull(getSession(false)) { "No session" }
        return super.changeSessionId()
    }
}

class OpsSessionsTest :
    FunSpec({
        val sessions = OpsSessions(Clock.systemUTC())

        afterEach { SecurityContextHolder.clearContext() }

        fun loggedIn(): OperatorAuthentication =
            OperatorAuthentication(UUID.randomUUID(), "Ada", LOGGED_IN, LOGGED_IN.plusSeconds(3600)).also {
                SecurityContextHolder.getContext().authentication = it
            }

        fun keptIn(request: MockHttpServletRequest): OperatorAuthentication {
            val session = request.getSession(false).shouldNotBeNull()
            val context = session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)
            return context.shouldBeInstanceOf<SecurityContext>().authentication.shouldBeInstanceOf<OperatorAuthentication>()
        }

        test("a session that removed a passkey moves to a new id and counts from after the end of sessions") {
            val operator = loggedIn()
            val request = ServletRequest()
            val before = request.getSession(true).shouldNotBeNull().id

            sessions.continueAfter(request, MockHttpServletResponse(), ENDED)

            request.getSession(false).shouldNotBeNull().id shouldNotBe before
            keptIn(request).run {
                operatorId shouldBe operator.operatorId
                authenticatedAt shouldBe LOGGED_IN
                validFrom shouldBe ENDED.plus(1, ChronoUnit.MICROS)
            }
        }

        test("one that another request dropped meanwhile for that end goes on in a new session") {
            val operator = loggedIn()
            val request = ServletRequest()
            val dropped = request.getSession(true).shouldNotBeNull()
            dropped.invalidate()
            val response = MockHttpServletResponse()

            sessions.continueAfter(request, response, ENDED)

            request.getSession(false).shouldNotBeNull().id shouldNotBe dropped.id
            keptIn(request).run {
                operatorId shouldBe operator.operatorId
                validFrom shouldBe ENDED.plus(1, ChronoUnit.MICROS)
            }
            response.getCookie("__Host-csrf").shouldNotBeNull()
        }
    })
