package idp.sharedkernel.persistence

import com.zaxxer.hikari.HikariDataSource
import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveAtLeastSize
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.beans.factory.support.StaticListableBeanFactory
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

private const val REGION = "eu-central-1"
private const val HOST = "db.example.com"
private const val VERIFIED = "jdbc:postgresql://$HOST:5433/idp?prepareThreshold=0&sslmode=verify-full"

private class Asked(
    val answer: () -> String = { "token" },
) : DatabaseTokens {
    val logins = mutableListOf<String>()

    override fun token(
        host: String,
        port: Int,
        user: String,
    ): String {
        logins += "$user@$host:$port"
        return answer()
    }
}

private fun login(
    tokens: DatabaseTokens = Asked(),
    region: String = REGION,
    profile: String = "prod",
): DatabaseLogin {
    val environment =
        StandardEnvironment().apply {
            setActiveProfiles(profile)
            propertySources.addFirst(MapPropertySource("test", mapOf("idp.database.iam-region" to region)))
        }
    val beans = StaticListableBeanFactory(mapOf("tokens" to tokens))
    return DatabaseLogin(environment, beans.getBeanProvider(DatabaseTokens::class.java))
}

private fun pool(
    url: String,
    user: String,
    password: String? = null,
) = HikariDataSource().also {
    it.jdbcUrl = url
    it.username = user
    it.password = password
    it.maximumPoolSize = 2
    it.minimumIdle = 0
    it.connectionTimeout = 2_000
}

private fun DataSource.user(): String? = JdbcTemplate(this).queryForObject("SELECT current_user", String::class.java)

class DatabaseLoginTest :
    FunSpec({
        /** A role of its own, since a role belongs to the whole cluster and this test changes its password. */
        class Role {
            val database = TestDatabase.migrated()
            val name = "login_${UUID.randomUUID().toString().replace("-", "")}"
            private val sql = JdbcTemplate(database.superuser())

            init {
                sql.execute("CREATE ROLE $name LOGIN")
            }

            fun changePassword(password: String) = sql.execute("ALTER ROLE $name PASSWORD '$password'")
        }

        context("with a region") {
            test("every connection of the pool asks for a token of its own, so one that expired in between does no harm") {
                Role().run {
                    var current = "first"
                    changePassword(current)
                    val tokens = Asked { current }
                    val pool = pool(database.verifiedUrl, name)
                    login(tokens).postProcessBeforeInitialization(pool, "dataSource")

                    pool.use {
                        it.connection.use { first ->
                            current = "second"
                            changePassword(current)

                            it.connection.use { second -> second.isValid(1) shouldBe true }
                            first.isValid(1) shouldBe true
                        }
                        tokens.logins shouldHaveAtLeastSize 2
                    }
                }
            }

            test("a login beside the pool asks for a token on every connection") {
                Role().run {
                    var current = "first"
                    changePassword(current)
                    val direct = login(Asked { current }).dataSource(database.verifiedUrl, name, "")
                    direct.user() shouldBe name

                    current = "second"
                    changePassword(current)

                    direct.user() shouldBe name
                }
            }

            test("the token is asked for the host, the port and the user of the URL") {
                val tokens = Asked()

                shouldThrowAny { login(tokens).dataSource(VERIFIED.replace(HOST, "127.0.0.1"), "app_runtime", "").connection }
                shouldThrowAny { login(tokens).dataSource(VERIFIED.replace("$HOST:5433", "127.0.0.1"), "provisioner", "").connection }

                tokens.logins shouldContainExactly listOf("app_runtime@127.0.0.1:5433", "provisioner@127.0.0.1:5432")
            }

            test("without a token a new connection fails in time, the open one works on, and the pool recovers") {
                Role().run {
                    changePassword("token")
                    var broken = false
                    val pool = pool(database.verifiedUrl, name)
                    login(Asked { if (broken) error("no credentials") else "token" }).postProcessBeforeInitialization(pool, "dataSource")

                    pool.use {
                        it.connection.use { open ->
                            broken = true
                            shouldThrow<SQLException> { it.connection }
                            open.isValid(1) shouldBe true

                            broken = false
                            it.user() shouldBe name
                        }
                    }
                }
            }

            test("a password beside the region is refused, and the refusal does not show it") {
                val refusal =
                    shouldThrow<IllegalStateException> {
                        login().postProcessBeforeInitialization(pool(VERIFIED, "app_runtime", "hunter2"), "dataSource")
                    }

                refusal.message shouldContain "app_runtime has a password beside DB_IAM_REGION"
                refusal.message shouldNotContain "hunter2"
                shouldThrow<IllegalStateException> { login().dataSource(VERIFIED, "provisioner", "hunter2") }.message shouldContain
                    "provisioner"
            }

            test("a URL that does not verify the server gets no token") {
                val tokens = Asked()
                listOf(
                    "jdbc:postgresql://$HOST/idp",
                    "jdbc:postgresql://$HOST/idp?sslmode=require",
                    "jdbc:postgresql://$HOST/idp?sslmode=verify-ca&prepareThreshold=0",
                    "jdbc:postgresql://$HOST/idp?sslmode=verify-fullish",
                ).forEach { url ->
                    shouldThrow<IllegalStateException> { login(tokens).dataSource(url, "app_runtime", "") }.message shouldContain
                        "no sslmode=verify-full"
                }
                tokens.logins shouldHaveSize 0
            }

            test("a URL of several hosts is refused, since a token is good for one") {
                shouldThrow<IllegalStateException> {
                    login().dataSource("jdbc:postgresql://a.example.com,b.example.com/idp?sslmode=verify-full", "app_runtime", "")
                }.message shouldContain "names no single host"
            }
        }

        context("without a region") {
            test("a deployed profile does not start") {
                listOf("prod", "staging").forEach { profile ->
                    shouldThrow<IllegalStateException> { login(region = "", profile = profile) }.message shouldContain
                        "DB_IAM_REGION is missing"
                }
            }

            test("another profile logs in with the password and asks for no token") {
                Role().run {
                    changePassword("secret")
                    val tokens = Asked()
                    val login = login(tokens, region = "", profile = "local")
                    val pool = pool(database.url, name, "secret")

                    login.postProcessBeforeInitialization(pool, "dataSource")

                    pool.use { it.user() shouldBe name }
                    login.dataSource(database.url, name, "secret").user() shouldBe name
                    tokens.logins shouldHaveSize 0
                }
            }
        }
    })
