package idp.app.product

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.text
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.testing.OpenApiContract
import idp.sharedkernel.testing.asMap
import idp.sharedkernel.testing.mappedOperations
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.io.File

private const val USER = "/api/product/users/{subject}"
private const val PUT = "PUT"
private const val DELETE = "DELETE"

class ProductContractTest :
    FunSpec({
        val contract = OpenApiContract(File("../../contracts/openapi/product.yaml"))
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s", "--idp.products.cache-ttl=0s")
        val products = Products(environment, application)
        val product = products.ready("Wiki")
        val backend = ProductBackend(application, product, environment.acme)

        afterSpec { application.close() }

        fun Reply.conforms(
            method: String,
            template: String,
            expected: Int,
        ): Reply {
            status shouldBe expected
            contract.statuses(method, template) shouldContain status
            if (body.isNotEmpty()) contract.responseSchema(method, template, status)?.let { contract.shouldMatch(json(), it) }
            return this
        }

        test("the controller and the contract list the same operations") {
            mappedOperations(application).filter { " /api/product/" in it }.toSet() shouldBe contract.operations
        }

        test("the request body names what the controller reads") {
            contract.requestSchema(PUT, PRODUCT_USERS)["properties"].asMap().keys shouldBe setOf("email", "username", "name")
        }

        test("every answer conforms") {
            val waiting = products.register("Waiting")
            products.give(waiting)
            val strange = ProductBackend(application, products.register("Strange"), environment.acme)

            val subject =
                backend
                    .ensure("ada@acme.test", "Ada")
                    .conforms(PUT, PRODUCT_USERS, 201)
                    .json()
                    .text("subject")
            backend.ensure("ada@acme.test").conforms(PUT, PRODUCT_USERS, 200)
            backend.ensureByUsername("00123").conforms(PUT, PRODUCT_USERS, 201)
            backend.ensureByUsername("00123").conforms(PUT, PRODUCT_USERS, 200)
            backend.ensureByUsername("0 0").conforms(PUT, PRODUCT_USERS, 422)
            backend.call(PUT, PRODUCT_USERS, "{").conforms(PUT, PRODUCT_USERS, 400)
            backend.call(PUT, PRODUCT_USERS, "{}", token = "none").conforms(PUT, PRODUCT_USERS, 401)
            strange.ensure("ada@acme.test").conforms(PUT, PRODUCT_USERS, 403)
            backend.ensure("${"a".repeat(1 shl 20)}@acme.test").conforms(PUT, PRODUCT_USERS, 413)
            backend.ensure("ada").conforms(PUT, PRODUCT_USERS, 422)
            ProductBackend(application, waiting, environment.acme).ensure("ada@acme.test").conforms(PUT, PRODUCT_USERS, 503)
            environment.entitle(environment.acme, Plan.FREE, limits = mapOf(Limit.MAX_USERS to 0))
            backend.ensure("grace@acme.test").conforms(PUT, PRODUCT_USERS, 409)
            environment.entitle(environment.acme, Plan.HUB)

            Browser(application).get(PRODUCT_KEYS).conforms("GET", PRODUCT_KEYS, 200)

            backend.remove(subject).conforms(DELETE, USER, 204)
            backend.remove("nobody").conforms(DELETE, USER, 404)
            backend.call(DELETE, "$PRODUCT_USERS/x", token = "none").conforms(DELETE, USER, 401)
            strange.remove(subject).conforms(DELETE, USER, 403)
            ProductBackend(application, waiting, environment.acme).remove(subject).conforms(DELETE, USER, 503)
        }
    })
