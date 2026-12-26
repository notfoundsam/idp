package idp.migrator

import idp.sharedkernel.persistence.DatabaseLogin
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.context.annotation.Import
import kotlin.system.exitProcess

@SpringBootApplication
@Import(DatabaseLogin::class)
class MigratorApplication

fun main(args: Array<String>) {
    exitProcess(runMigrator(*args))
}

fun runMigrator(
    vararg args: String,
    sources: Array<Class<*>> = arrayOf(MigratorApplication::class.java),
): Int =
    try {
        SpringApplication.exit(SpringApplication(*sources).run(*args))
    } catch (_: Exception) {
        // SpringApplication has already logged the failure. The release pipeline only reads the exit code.
        1
    }
