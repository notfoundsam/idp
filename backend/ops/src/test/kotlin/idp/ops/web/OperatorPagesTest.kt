package idp.ops.web

import idp.ops.OpsClient
import idp.ops.OpsEnvironment
import idp.ops.OpsResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.nio.file.Files

private const val PAGE = """<!doctype html><title>ops</title><div id="app"></div>"""
private const val SCRIPT = "export const ops = 1"
private const val CLOSED_POLICY = "default-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'"

/** The headers and caching that the pages of the other apps get from nginx and CloudFront, the one source for both. */
private val webHeaders: Map<String, String> =
    JsonMapper()
        .readTree(File("../../infra/web/security-headers.json"))
        .properties()
        .associate { (name, value) -> name to value.asString() }
private val caching = JsonMapper().readTree(File("../../infra/web/spa-routes.json")).get("cacheControl")

private fun directives(value: String?): Set<String> =
    value
        .orEmpty()
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()

class OperatorPagesTest :
    FunSpec({
        val environment = OpsEnvironment()
        val outside = Files.createTempDirectory("ops-pages").toFile()
        outside.resolve("secret.txt").writeText("secret")
        val pages = outside.resolve("pages").apply { mkdir() }
        pages.resolve("index.html").writeText(PAGE)
        pages.resolve("assets").mkdir()
        pages.resolve("assets/index-0a1b2c3d.js").writeText(SCRIPT)
        val application = environment.start("--spring.web.resources.static-locations=file:${pages.absolutePath}")
        val port = application.environment.getProperty("local.server.port")

        afterSpec {
            application.close()
            outside.deleteRecursively()
        }

        fun browser() = OpsClient(port)

        fun OpsResponse.isPage() {
            status shouldBe 200
            body shouldBe PAGE
            header("Content-Type").orEmpty() shouldStartWith "text/html"
            directives(header("Cache-Control")) shouldBe directives(caching.get("pages").asString())
        }

        test("the root, the mailed link and any path of the app answer the page") {
            listOf("/", "/enrol", "/operators", "/operator-changes/0b4f3c1e-7a52-4d9e-9a3c-5f0e2d8b6a41", "/index.html").forEach {
                browser().get(it).isPage()
            }
        }

        test("a page carries the headers of infra/web/security-headers.json, which allow its own scripts and styles alone") {
            val page = browser().get("/enrol")
            webHeaders.forEach { (name, value) -> page.header(name) shouldBe value }
            browser().get("/assets/index-0a1b2c3d.js").header("Content-Security-Policy") shouldBe webHeaders["Content-Security-Policy"]
        }

        test("a hashed asset is kept for a year") {
            val asset = browser().get("/assets/index-0a1b2c3d.js")
            asset.status shouldBe 200
            asset.body shouldBe SCRIPT
            asset.header("Content-Type").orEmpty() shouldStartWith "text/javascript"
            directives(asset.header("Cache-Control")) shouldBe directives(caching.get("assets").asString())
        }

        test("a missing asset or file is a 404, not the page, so an old tab learns that it must reload") {
            listOf("/assets/gone-00000000.js", "/assets/", "/assets/nested/", "/favicon.ico", "/robots.txt", "/api").forEach {
                val missing = browser().get(it)
                missing.status shouldBe 404
                (missing.body == PAGE) shouldBe false
            }
        }

        test("an API path never falls back to the page and keeps the closed policy of the API") {
            listOf("/api/", "/api/unknown", "/api/unknown/deeper").forEach {
                val answer = browser().get(it)
                answer.status shouldBe 404
                (answer.body == PAGE) shouldBe false
                answer.header("Content-Security-Policy") shouldBe CLOSED_POLICY
                answer.header("Cache-Control") shouldBe "no-store"
            }
        }

        test("a path that climbs out of the pages reaches no file beside them") {
            listOf("/..%2fsecret.txt", "/%2e%2e/secret.txt", "/assets/..%2f..%2fsecret.txt", "/assets/%2e%2e/%2e%2e/secret.txt").forEach {
                val answer = browser().get(it)
                answer.body.contains("secret") shouldBe false
                (answer.status == 200 && answer.body != PAGE) shouldBe false
            }
        }

        test("a page loads after its session ended, while the API answers 401") {
            val operator = environment.signedIn(port)
            operator.get("/api/session").status shouldBe 200
            environment.reenrol(operator.operator)

            operator.get("/").isPage()
            operator.get("/api/session").status shouldBe 401
        }
    })
