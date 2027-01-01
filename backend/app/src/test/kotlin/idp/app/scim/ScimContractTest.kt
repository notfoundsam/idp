package idp.app.scim

import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.text
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.testing.OpenApiContract
import idp.sharedkernel.testing.asMap
import idp.sharedkernel.testing.mappedOperations
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.io.File

private const val USER = "/api/scim/v2/Users/{id}"
private const val GROUP = "/api/scim/v2/Groups/{id}"

class ScimContractTest :
    FunSpec({
        val contract = OpenApiContract(File("../../contracts/openapi/scim.yaml"), "application/scim+json")
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s")
        val directory = DirectoryClient(application, environment.acme, application.directoryToken(environment.acme).value)

        afterSpec { application.close() }

        /** An attribute without a value is left out, so a body holds the required ones and no other than the contract names. */
        fun Reply.conforms(
            method: String,
            template: String,
            expected: Int,
        ): Reply {
            status shouldBe expected
            contract.statuses(method, template) shouldContain status
            val schema = contract.responseSchema(method, template, status) ?: return this
            header("Content-Type").shouldNotBeNull() shouldStartWith "application/scim+json"
            val named = schema["properties"]?.asMap()?.keys ?: return this
            withClue("$method $template $status") {
                named shouldContainAll json().propertyNames().toList()
                json().propertyNames().toList() shouldContainAll (schema["required"] as List<*>).map { it as String }
            }
            return this
        }

        test("the controller and the contract list the same operations") {
            mappedOperations(application).filter { " /api/scim/" in it }.toSet() shouldBe contract.operations
        }

        test("the users conform, also when refused") {
            val body = """{"userName":"ada@acme.test","displayName":"Ada","externalId":"a"}"""
            val id =
                directory
                    .post(SCIM_USERS, body)
                    .conforms("POST", SCIM_USERS, 201)
                    .json()
                    .text("id")
            directory.post(SCIM_USERS, body).conforms("POST", SCIM_USERS, 409)
            directory.post(SCIM_USERS, "[]").conforms("POST", SCIM_USERS, 400)
            directory.get(SCIM_USERS).conforms("GET", SCIM_USERS, 200)
            directory.get("$SCIM_USERS?filter=x").conforms("GET", SCIM_USERS, 400)
            directory.get("$SCIM_USERS/$id").conforms("GET", USER, 200)
            directory.put("$SCIM_USERS/$id", "{}").conforms("PUT", USER, 200)
            directory.put("$SCIM_USERS/$id", """{"userName":"x y"}""").conforms("PUT", USER, 400)
            directory.put("$SCIM_USERS/$id", """{"userName":"x"}""").conforms("PUT", USER, 200)
            directory.patch("$SCIM_USERS/$id", """{"op":"replace","value":{"active":true}}""").conforms("PATCH", USER, 200)
            directory.patch("$SCIM_USERS/$id", "{}").conforms("PATCH", USER, 400)
            directory.delete("$SCIM_USERS/$id").conforms("DELETE", USER, 204)
            directory.get("$SCIM_USERS/$id").conforms("GET", USER, 404)
            directory.put("$SCIM_USERS/$id", "{}").conforms("PUT", USER, 404)
            directory.patch("$SCIM_USERS/$id").conforms("PATCH", USER, 404)
            directory.delete("$SCIM_USERS/$id").conforms("DELETE", USER, 404)
        }

        test("the groups conform, also when refused") {
            val id =
                directory
                    .post(SCIM_GROUPS, """{"displayName":"Sales"}""")
                    .conforms("POST", SCIM_GROUPS, 201)
                    .json()
                    .text("id")
            directory.post(SCIM_GROUPS, """{"displayName":"Sales"}""").conforms("POST", SCIM_GROUPS, 409)
            directory.post(SCIM_GROUPS, "{}").conforms("POST", SCIM_GROUPS, 400)
            directory.get(SCIM_GROUPS).conforms("GET", SCIM_GROUPS, 200)
            directory.get("$SCIM_GROUPS/$id").conforms("GET", GROUP, 200)
            directory.put("$SCIM_GROUPS/$id", """{"displayName":"Sales"}""").conforms("PUT", GROUP, 200)
            directory.patch("$SCIM_GROUPS/$id", """{"op":"replace","value":{"displayName":"Trade"}}""").conforms("PATCH", GROUP, 204)
            directory.patch("$SCIM_GROUPS/$id", "{}").conforms("PATCH", GROUP, 400)
            directory.delete("$SCIM_GROUPS/$id").conforms("DELETE", GROUP, 204)
            directory.get("$SCIM_GROUPS/$id").conforms("GET", GROUP, 404)
        }

        test("the description conforms, and a refusal before the controller too") {
            val described = listOf("ServiceProviderConfig", "ResourceTypes", "Schemas").map { "/api/scim/v2/$it" }
            described.forEach { directory.get(it).conforms("GET", it, 200) }
            described.forEach { DirectoryClient(application, environment.acme, "none").get(it).conforms("GET", it, 401) }
            environment.entitle(environment.acme, Plan.FREE)
            described.forEach { directory.get(it).conforms("GET", it, 403) }
            environment.entitle(environment.acme, Plan.HUB)
        }
    })
