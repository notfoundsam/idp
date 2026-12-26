package idp.sharedkernel.persistence

import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.util.Credentials
import idp.sharedkernel.persistence.adapter.aws.RdsTokens
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.jdbc.datasource.DriverManagerDataSource
import javax.sql.DataSource

private val ADDRESS = Regex("^jdbc:postgresql://([^:/?,]+)(?::(\\d+))?/")
private val VERIFIED = Regex("[?&]sslmode=verify-full(&|$)")
private const val DEFAULT_PORT = 5432
private const val REGION = "idp.database.iam-region"

/** A short-lived password for one login, which Postgres checks with IAM. */
fun interface DatabaseTokens {
    fun token(
        host: String,
        port: Int,
        user: String,
    ): String
}

/**
 * How a program logs in to Postgres: with a password locally, and with a token of its task role in AWS, where `DB_IAM_REGION` is set
 * and no password exists. Postgres checks a token only at the login, so every new connection asks for one and an open one keeps working.
 * A program imports this class, which then gives the tokens to its pool.
 */
class DatabaseLogin(
    environment: Environment,
    tokens: ObjectProvider<DatabaseTokens>,
) : BeanPostProcessor {
    private val tokens: DatabaseTokens?

    init {
        val region = environment.getProperty(REGION).orEmpty()
        check(region.isNotBlank() || !environment.acceptsProfiles(Profiles.of("prod | staging"))) {
            "DB_IAM_REGION is missing: a deployed program logs in to Postgres with a token of its task role"
        }
        this.tokens = if (region.isBlank()) null else tokens.getIfAvailable { RdsTokens.create(region) }
    }

    override fun postProcessBeforeInitialization(
        bean: Any,
        beanName: String,
    ): Any {
        if (bean is HikariDataSource && tokens != null) {
            val login = login(bean.jdbcUrl, bean.username, bean.password, tokens)
            bean.setCredentialsProvider { Credentials.of(bean.username, login()) }
        }
        return bean
    }

    /** A login beside the pool of the program, with a new connection for every use. */
    fun dataSource(
        url: String,
        user: String,
        password: String,
    ): DataSource {
        val secret = if (tokens == null) ({ password }) else login(url, user, password, tokens)
        return object : DriverManagerDataSource(url, user, "") {
            override fun getPassword(): String = secret()
        }
    }

    private fun login(
        url: String,
        user: String,
        password: String?,
        tokens: DatabaseTokens,
    ): () -> String {
        check(password.isNullOrEmpty()) { "$user has a password beside DB_IAM_REGION" }
        check(VERIFIED.containsMatchIn(url)) { "The URL of $user has no sslmode=verify-full, so another server could take its token" }
        val address = checkNotNull(ADDRESS.find(url)) { "The URL of $user names no single host" }
        val (host, port) = address.destructured
        return { tokens.token(host, port.toIntOrNull() ?: DEFAULT_PORT, user) }
    }
}
